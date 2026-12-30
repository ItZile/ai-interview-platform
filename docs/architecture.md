# 从提交回答到确认评分

[项目首页](../README.md) · [接口与监控](api.md) · [双实例实验](benchmark.md)

![出题和评分的请求入口、模型调用和评分保存](images/architecture.svg)

[简历上传](../src/main/java/com/example/controller/ResumeController.java)使用 PDFBox 提取文本，再由 [AiService](../src/main/java/com/example/service/AiService.java) 组织出题和评分。两项业务共享调用顺序，各自使用独立的并发、熔断和重试策略。只有评分会写入面试记录。

<a id="score-flow"></a>

## 流式评分时序

下图跟踪一个需要实际生成评分的请求。前端通过 POST 建立 SSE 连接。控制器把评分交给独立线程池，AI 工作线程按顺序消费分片，回调控制器推送预览。

![流式评分时序。模型逐段返回文本，完整评分通过校验后写入缓存，保存确认后控制器发送 done。](images/evaluation.svg)

| 另一条请求何时到达 | 它如何取得评分 | 浏览器看到什么 |
|---|---|---|
| 同一进程已有相同计算 | 等待已有的 `CompletableFuture`，最多 45 秒 | 成功时直接收到 `done` |
| 另一实例正在计算 | 首查缓存未命中，最多等锁 45 秒，获得锁后再次查缓存 | 若锁内命中，直接收到 `done` |
| 完整评分已缓存 | 从 Redis 读取完整结果，缓存有效期 5 分钟 | 直接收到 `done` |
| 持锁方失败，尚未写入缓存 | 下一个拿到锁的请求复查后仍未命中，可以发起新的计算 | 新的流式执行者可收到 `delta` |

以上成功路径都需要确认保存。Redis 保存的是完整评分文本，不保留分片列表。超时未拿到锁时抛出超时错误，不绕过锁直接请求模型。

代码入口包括[评分控制器](../src/main/java/com/example/controller/InterviewController.java)、[单进程合并](../src/main/java/com/example/guard/AiSingleFlightService.java)、[分布式锁与结果缓存](../src/main/java/com/example/guard/AiDistributedDedupService.java)和[评分校验](../src/main/java/com/example/service/Evaluation.java)。

## 同一份评分能保存两条记录吗？

可以。换一个会话提交完全相同的问答时，模型结果仍可能有效，但两个会话各自保留一条记录。[换会话实验](benchmark.md)中，第二个会话新增 1 行，模型新增调用为 0 次。

| 用途 | 键的组成 | 生效范围 |
|---|---|---|
| 简历出题 | 阶段名与模板版本、岗位、难度、类型、题量、简历文本的 SHA-256 前 16 个十六进制字符 | 相同提取文本及配置 |
| 答案评分 | 阶段名与问答摘要。先给问题加评分模板版本前缀，再对问题和答案分别加长度前缀，计算 SHA-256 | 同一模式下完全相同的问答 |
| 保存评分 | 将带长度前缀的会话 ID 与不含模板版本的模式隔离问答键拼接，计算 SHA-256 | MySQL 用 `(user_id, idempotency_key)` 复合唯一索引判重 |

[键生成器](../src/main/java/com/example/guard/AiSingleFlightKeyBuilder.java)按业务区分键。[模拟模式](../src/main/java/com/example/model/AiMode.java)为模型键增加 `:mock:v1` 后缀，因此缓存、锁和写入键都与真实模式隔离。聊天记录也分开保存。

[InterviewService](../src/main/java/com/example/service/InterviewService.java) 在异步线程中用 `TransactionTemplate` 开启事务。每次尝试创建新的记录对象。瞬时数据库异常回滚后最多再试一次。发生唯一键冲突时，先退出失败事务，再[按用户和幂等键回查](../src/main/java/com/example/mapper/InterviewRecordMapper.java)。查到就返回首次保存的评分，查不到则报告失败。

缓存过期后重新生成的预览可能与历史评分不同，页面以最终 `done` 为准。若保存超过 5 秒，接口会报告保存未确认，后台事务仍可能成功。保留原会话和问答再次提交，才能命中同一条业务记录。

## 调用保护与并发预算

[调用保护代码](../src/main/java/com/example/guard/AiCallGuardService.java)从内向外构造装饰器，实际执行顺序为 **熔断 → 舱壁 → 重试 → 超时**。熔断器拒绝调用或舱壁已满时，请求不会进入重试器。舱壁不排队。

| 阶段 | 单实例并发上限 | 单次超时 | 额外重试 |
|---|---:|---:|---|
| 简历出题 | 4 | 20 秒 | 无 |
| 答案评分 | 8 | 20 秒 | 仅连接失败或建立连接超时，等待 100 ms 后至多重试 1 次 |

- Spring AI 自身的 `max-attempts` 为 1。非模拟模式下，[HTTP 客户端配置](../src/main/java/com/example/config/AiHttpClientConfig.java)在 Spring Boot 管理的同步 `RestClient.Builder` 上关闭 Apache HttpClient 自动重试，避免 429、503 响应在调用护栏内部触发额外 HTTP 请求。读取超时不重发。已累积分片后发生异常，评分流终止，未完成的评分不会写入结果缓存。
- 首个实例失败并释放锁后，另一实例仍可为自己的请求重新计算。同一批并发请求在这种情况下可能产生多次模型调用。[故障恢复实验](running.md#recovery-check)分别核对各实例的调用尝试与模型实际收包数。
- 两个阶段分别维护熔断器。计数窗口为 50 次，至少统计 10 次，失败率阈值为 50%，打开后等待 30 秒。舱壁已满、执行器拒绝和线程中断不计入上游失败率。详见[应用配置](../src/main/resources/application.yaml)。
- 超时取消只会请求中断本地任务，远端模型可能继续运行。模型调用超时、等待同键任务、等锁和确认写入各有计时，20 秒只覆盖单次模型尝试。

[线程池配置](../src/main/java/com/example/config/ThreadPoolConfig.java)将三类任务分开，避免等待共享结果的评分任务占满模型执行线程。

| 线程池 | 核心 / 最大线程 | 队列容量 | 承担的工作 |
|---|---:|---:|---|
| `evaluationStreamExecutor` | 4 / 16 | 0 | SSE 评分、等待共享结果和确认保存 |
| `aiIoExecutor` | 16 / 16 | 200 | 执行模型请求，消费流式输出 |
| `asyncExecutor` | 4 / 8 | 200 | 在事务中写入，处理冲突回查和有限重试 |

<a id="limits"></a>

## 当前边界

- **请求合并仍占线程。** 同步接口在请求线程等待，SSE 在评分线程等待。一个实例最多同时执行 16 个评分流任务。双实例 100 并发实验使用同步接口。
- **客户端断开后，计算可能继续。** 控制器停止向已关闭的连接发送消息。共享计算仍可能被其他请求复用，已提交的保存任务也可能执行完毕。进程退出无法保证尚未提交的内存任务得到恢复。
- **评分缓存不包含所有上下文。** 真实模式的键没有单独纳入模型版本、提示词版本、采样参数或用户身份。更换评分规则时，旧缓存可能继续生效。多租户或个性化评分需要重新设计共享范围。
- **多轮追问单独处理。** [聊天服务](../src/main/java/com/example/service/ChatMemoryService.java)按用户、模式、会话、题目和原回答划分上下文，模型完整回复后用 Redis Lua 一次写入用户消息和面试官回复，裁剪至最近 5 轮，续期 2 小时。客户端可停止读取，后端设置 45 秒分片空闲超时。浏览器取消不能保证已发送的模型请求立即停算。追问没有接入上述出题和评分容错链。
- **本地演示使用单账号。** 用户体系尚未对接真实账号库。入口按固定时间窗口限流，窗口边界可能产生短时突发。
