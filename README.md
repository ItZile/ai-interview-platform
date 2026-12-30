# 智能面试平台 · AI Interview Platform

上传一份 PDF 简历，选择面试题并作答，逐段查看技术、表达和逻辑评分。浏览器内置示例简历和本地模拟模型，无需 API Key 即可体验。多轮追问通过 [SSE 接口](docs/api.md) 提供。

**Java 17 · Spring Boot 3 · Spring AI · Redis · Redisson · Resilience4j · MyBatis-Plus · MySQL**

[快速启动](#quick-start) · [并发实验](#concurrency) · [评分时序](docs/architecture.md#score-flow) · [故障恢复](docs/running.md#recovery-check) · [接口与监控](docs/api.md)

在双实例冷缓存实验中，**100 个相同的同步评分请求全部成功，模拟模型收到 1 次 HTTP 请求，MySQL 新增 1 条记录**。可以在本机复现实验，分别核对应用指标、模型收包数和数据库行数。

<a id="quick-start"></a>

## 快速启动

准备 Python 3.11+ 和 Docker Compose（Linux 容器，支持 `up --wait`）。在项目根目录执行以下命令。首次构建需要联网下载镜像和依赖。

```bash
python scripts/compose.py demo
```

1. 打开 [本地演示页](http://127.0.0.1:18080/index.html)，确认右上角显示「本地模拟」。账号是 `admin`，密码见首次启动时生成的 `.env.mock` 中的 `DEMO_LOGIN_PASSWORD`。
2. 点击「使用示例简历」，选一道题。先回答「用缓存」，再补充如何加锁、二次检查和验证效果，观察评分建议的变化。
3. 点击「提交答案并评分」。分片到达时页面显示预览，确认写入后显示「评分已保存」。在同一会话重交相同答案，观察页面如何直接显示最终评分。

![本地模拟模式下，Redis 面试题的作答、三维评分和改进建议](docs/images/demo-score.png)

演示模式使用[本地规则](src/main/java/com/example/model/MockInterviewModel.java)生成题目和评分，实际执行 PDF 解析、鉴权、请求合并、SSE 推送和数据库写入。运行 `python scripts/compose.py stop` 停止演示并保留数据。

也可以[用 Maven 启动](docs/running.md#maven-start)或[接入 DeepSeek](docs/running.md#docker-start)。真实模式会把简历文本和回答发送给模型服务，请使用脱敏材料并留意调用费用。

<a id="concurrency"></a>

## 100 个并发请求如何合并

两个应用实例共享 Redis 和 MySQL。关闭入口限流后，向每个实例各发送 50 个同步评分请求。用户、会话、题目和回答均相同，初始缓存为空。

```bash
python scripts/compose.py test-dual
```

| 检查点 | 正常批次的实测结果 |
|---|---|
| 进程内 Single-flight | 两个实例各有 1 个执行者，另外 98 个请求等待共享结果 |
| Redis 与 Redisson | 两个执行者首次查缓存都未命中。一个持锁计算，另一个拿锁后复查命中 |
| 模型调用 | 应用记录 1 次调用尝试，独立的 HTTP 模拟模型收到 1 次请求 |
| MySQL 写入 | 1 次插入成功，99 次唯一键冲突后回查。换会话重交相同问答可复用评分，新会话单独保存 1 行 |

通过后查看 `target/dual-check.json`。该测试主动控制模型响应时机，以复现两端同时未命中的情况。原始压测另有[实验条件和延迟分布](docs/benchmark.md)及[原始计数器](docs/benchmark-20261222.json#L104-L123)。

以每个请求都调用一次模型为假设基线，这批请求的调用次数减少 **99%**。该比例不能直接换算为费用节省或持续吞吐量。持锁方调用失败后，另一实例可以为自己的请求重新计算。

## 系统架构

![请求经过 JWT 和按用户限流。出题和评分共享去重与容错逻辑，每个评分请求分别确认事务写入。](docs/images/architecture.svg)

计算和写入使用不同的键。同一问答可在缓存有效期内复用评分，换一个面试会话仍能各自保存记录。缓存只保存通过校验的完整评分，命中时无需回放历史分片。

| 从代码看设计 | 入口 |
|---|---|
| 同步评分和流式评分怎样共享结果？ | [InterviewController](src/main/java/com/example/controller/InterviewController.java) · [AiService](src/main/java/com/example/service/AiService.java) |
| 两个实例同时未命中缓存怎么办？ | [进程内合并](src/main/java/com/example/guard/AiSingleFlightService.java) · [拿锁后复查](src/main/java/com/example/guard/AiDistributedDedupService.java) |
| 哪些失败可以重试？ | [容错装饰链](src/main/java/com/example/guard/AiCallGuardService.java) · [阶段配置](src/main/resources/application.yaml) |
| 两次提交如何返回首次保存的评分？ | [幂等键](src/main/java/com/example/guard/AiSingleFlightKeyBuilder.java) · [事务与回查](src/main/java/com/example/service/InterviewService.java) · [唯一索引](src/main/resources/sql/schema.sql) |
| 怎样定位一次异步请求？ | [TraceId 入口](src/main/java/com/example/filter/TraceIdFilter.java) · [MDC 跨线程传递](src/main/java/com/example/config/MdcTaskDecorator.java) |

[查看流式评分时序图与失败路径](docs/architecture.md#score-flow) · [查看接口和指标](docs/api.md)

## 怎样验证异常处理

```bash
python scripts/compose.py test-recovery
```

[故障恢复测试](docs/running.md#recovery-check)使用独立的双实例环境，包含一次 20 秒的超时等待。结果写入 `target/recovery-check.json`。

| 注入的故障 | 客户端与数据状态 |
|---|---|
| 模型返回 503 | 第一实例的执行者与等待者收到 502，另一实例可以接手。两次模型请求最终只保存一行 |
| 模型在首个分片后断流 | SSE 返回 `error`，不保存、不缓存残缺的评分 |
| 模型响应超时 | 同步接口返回 504，不自动重发。远端仍可能完成推理 |
| 数据库拒绝写入 | 前端收到 `SAVE_UNCONFIRMED`。数据库恢复后，在缓存有效期内用原会话重提交可复用评分 |

## 其他验证命令

| 命令 | 检查内容 |
|---|---|
| `mvn test` | Java 测试，无需启动 Redis 和 MySQL |
| `mvn -Pquality verify` | Spotless 格式检查、测试、打包和 JaCoCo 报告 |
| `node scripts/test-score-stream.cjs` | 前端 SSE 解析、中文分片及错误处理，需要 Node 20+ |
| `python scripts/compose.py test` | PDF 上传、出题、流式评分、重复保存和追问 |
| `python scripts/compose.py test-real` | 使用占位密钥验证真实模式启动，跳过外部模型调用 |

[CI 工作流](.github/workflows/ci.yml)包含上述检查、双实例合并和故障恢复实验。[本地复现与报告位置](docs/running.md#ci)

项目面向本地单账号演示。等待共享结果仍会占用线程，异步写入没有持久化队列，多轮追问尚未接入出题和评分的容错链。详见[设计边界](docs/architecture.md#limits)。
