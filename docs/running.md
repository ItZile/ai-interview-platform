# 运行、升级与测试

[返回首页](../README.md) · [接口与监控](api.md) · [复现压测](benchmark.md)

以下命令均在项目根目录执行。

## 本地模拟模式

使用 Docker Desktop（Linux 容器）、支持 `up --wait` 的 Compose 和 Python 3。

```bash
python scripts/compose.py demo
```

首次启动会生成 `.env.mock`。用其中的 `DEMO_LOGIN_PASSWORD` 登录 [模拟页面](http://127.0.0.1:18080/index.html)，选择示例简历并作答。若端口被占用，修改 `.env.mock` 中的 `APP_PORT` 并重新运行。

```bash
# 查看服务状态
docker compose --env-file .env.mock -p interview-mock ps
# 停止服务，保留 MySQL 数据卷
python scripts/compose.py stop
```

脚本将模型密钥置空，启用 `mock` Profile，并使用独立的 Compose 项目 `interview-mock`。请保留本地配置文件，重新生成密码不会同步修改现有数据库账号。

<a id="docker-start"></a>

## Docker Compose 与真实模型

在项目根目录操作。需要 Docker 的 Linux 容器、BuildKit 和支持 `up --wait` 的 Compose。首次构建需要联网下载镜像和 Maven 依赖。宿主机无需安装 Java、Maven、MySQL 或 Redis。

**自动验证**可运行以下命令。建议使用 Python 3.11+，脚本仅依赖标准库，无需真实 API Key。

```bash
python scripts/compose.py test
python scripts/compose.py test-real
python scripts/compose.py test-dual
python scripts/compose.py test-recovery
```

每条命令使用独立项目名、临时密码和随机本机端口。前两条验证首页、登录、JWT、TraceId 和 Prometheus 指标。`test` 在模拟模式下继续验证 PDF 上传、出题、流式评分、重复写入和追问。`test-real` 用占位密钥验证真实模式启动。`test-dual` 验证[双实例并发合并和换会话保存](benchmark.md#dual-check)。`test-recovery` 验证[模型故障和写入失败后的恢复](#recovery-check)。测试结束后清理本次测试的容器、网络、数据卷和应用镜像。

**首次连接真实模型**时先生成配置。有旧数据卷请先阅读[升级步骤](#docker-upgrade)。

```bash
python scripts/compose.py init
```

生成的 `.env` 包含随机数据库密码、JWT 签名密钥和演示登录密码。脚本保留已有文件。填入 `DEEPSEEK_API_KEY` 后再启动。也可以手动复制 `.env.example` 为 `.env` 并填写[配置表](#runtime-settings)中的必填项。终端里的同名环境变量优先于文件。

```bash
docker compose config --quiet
docker compose up --build --wait --wait-timeout 180
docker compose ps
```

首次启动时 MySQL 自动执行 [schema.sql](../src/main/resources/sql/schema.sql)。应用等到业务账号能读到复合唯一索引、Redis 返回 PONG 才启动。应用健康检查通过后，打开 [面试页面](http://127.0.0.1:8080/index.html)。健康检查不校验模型账号的额度和可用性。

在页面输入 `.env` 中的 `DEMO_LOGIN_PASSWORD` 即可登录。已有 JWT 时也可手动填写。真实模式会将简历文本和回答提交给模型服务，建议使用脱敏材料，出题、评分和对话可能产生费用。Compose 负责校验数据库及登录配置，模型密钥由应用启动时检查。

| 操作或现象 | 处理方法 |
|---|---|
| 8080 已占用 | 在 `.env` 设置 `APP_PORT=18081`，重新执行启动命令并使用新端口。MySQL 和 Redis 不映射到宿主机。 |
| 服务未就绪 | 用 `docker compose ps -a` 确认状态，用 `docker compose logs --tail 80 mysql redis app` 定位失败的服务。 |
| 更改配置或代码 | 重新执行 `docker compose up --build --wait --wait-timeout 180`。 |
| Docker 重启后恢复本地演示 | 运行 `docker compose up --wait`。三个服务均需手动启动。 |
| 停止并保留 MySQL 数据 | 执行 `docker compose down`。再次启动时使用同一项目名和数据库凭据。不要加 `-v`，它会删除数据卷。 |

<a id="docker-upgrade"></a>

### 复用旧版 MySQL 数据卷

<a id="report-upgrade"></a>

**从已有评分表的版本升级**　新建数据卷会自动创建 `interview_report`。旧数据卷请先备份，然后使用有建表权限的账号在原库执行 [schema.sql](../src/main/resources/sql/schema.sql) 中的 `CREATE TABLE IF NOT EXISTS interview_report` 段。已有评分表无需清空，旧评分不会自动补出题目和原回答。使用受限业务账号时，给报告表单独授予读写权限。

```sql
GRANT SELECT, INSERT, UPDATE, DELETE ON interview_platform.interview_report TO 'interview_app'@'%';
```

**更早的 root 直连版本**


旧版应用使用 root 连接数据库。先备份数据和原配置，停止旧版应用，沿用原 Compose 项目名。已有数据卷不会重新执行初始化脚本，也不会根据环境变量自动改密或创建用户。

1. 将旧的 `SPRING_DATASOURCE_PASSWORD` 原值填入 `MYSQL_ROOT_PASSWORD`。给 `SPRING_DATASOURCE_PASSWORD` 设置独立的新密码，建议使用随机十六进制串。保留其他配置。
2. 执行 `docker compose up -d mysql`，再执行 `docker compose exec -e MYSQL_HISTFILE=/dev/null mysql mysql -uroot -p`，按提示输入旧 root 密码。此时业务账号还没创建，健康检查可能暂时失败。
3. 如果尚无 `interview_app` 账号，将下方占位文本换成新密码，在 MySQL 客户端执行。已有账号时核对密码和权限即可。

```sql
CREATE USER 'interview_app'@'%' IDENTIFIED BY '<新业务密码>';
GRANT SELECT, INSERT ON interview_platform.* TO 'interview_app'@'%';
SHOW CREATE TABLE interview_platform.interview_record;
```

4. 确认存在唯一索引 `uk_user_idem (user_id, idempotency_key)`。旧表缺列时先核对 [schema.sql 末尾的迁移说明](../src/main/resources/sql/schema.sql)。退出客户端，执行完整启动命令，检查原记录是否仍在。

<a id="maven-start"></a>

## 本机 Maven

### 1. 环境要求

JDK 17+、Maven 3.8+、MySQL 8、Redis。需要页面时使用 Node 22.13+ 和 npm，先从项目根目录构建前端。

```bash
cd frontend
npm ci
npm run build
cd ..
```

Maven 将 `frontend/dist` 打包到 JAR 的静态资源目录。仅跑后端测试可以不构建前端，这时静态资源测试会跳过。前端开发时可在 `frontend` 运行 `npm run dev`，默认代理到本机 18080 端口的模拟应用。

### 2. 初始化数据库

```bash
mysql -u root -p < src/main/resources/sql/schema.sql
```

执行后核对唯一索引是否存在：

```sql
SHOW CREATE TABLE interview_record;
-- 应包含: UNIQUE KEY `uk_user_idem` (`user_id`,`idempotency_key`)
```

<a id="runtime-settings"></a>

### 3. 配置运行环境

应用只提供单用户演示登录。直接启动时默认监听 127.0.0.1，Compose 只把端口发布到本机。请使用模拟简历。

通过应用主入口启动时，缺失或空白的必填项会触发启动检查，日志列出所缺变量名。请重启应用加载新配置。

| 环境变量 | 用途 |
|---|---|
| `MYSQL_ROOT_PASSWORD` | 仅 Compose 需要，供 MySQL 初始化管理员账号，应用容器不接收该值。 |
| `SPRING_DATASOURCE_PASSWORD` | 应用数据库密码。Compose 使用 `interview_app`，本机使用配置的数据库账号。 |
| `JWT_SECRET_BASE64` | 至少 32 个随机字节的标准 Base64 编码。所有应用实例使用同一个值，更换后需重新登录。 |
| `DEMO_LOGIN_PASSWORD` | 演示账号 admin 的独立密码。 |
| `DEEPSEEK_API_KEY` | 真实模式必填，模拟模式无需设置。 |
| `SPRING_PROFILES_ACTIVE` | 默认连接真实模型。本机 Maven 启动时可设为 `mock` 使用本地规则，仍需配置数据库、Redis、JWT 和登录密码。 |
| `APP_PORT` | 可选，Compose 绑定在 127.0.0.1 的端口，默认 8080。 |

本机启用模拟模式时，用当前进程的演示密码登录。页面上的 `.env.mock` 提示适用于 Compose 辅助脚本。

本机运行时在 IDE 或启动进程中设置变量。数据库用户名默认为 root，可用 `SPRING_DATASOURCE_USERNAME` 覆盖。PowerShell 7.2 及以上版本的示例仅为本次会话生成签名密钥，其他变量通过隐藏输入设置。

```powershell
$env:JWT_SECRET_BASE64 = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$env:SPRING_DATASOURCE_PASSWORD = Read-Host 'MySQL password' -MaskInput
$env:DEMO_LOGIN_PASSWORD = Read-Host 'Demo password' -MaskInput
$env:DEEPSEEK_API_KEY = Read-Host 'Model API key' -MaskInput
```

Maven 不会自动加载 `.env`。避免提交本地配置、日志、展开后的 Compose 配置或真实简历。

### 4. 启动

```bash
# 先确保 Redis 已启动
mvn spring-boot:run
```

打开 [面试页面](http://127.0.0.1:8080/index.html)，用当前进程的 `DEMO_LOGIN_PASSWORD` 登录。

## 测试与复现

| 命令 | 依赖与验证范围 |
|---|---|
| `mvn test` | JDK 17、Maven。运行全部 Java 测试，包含 Spring 上下文、鉴权、配置、合并、容错、评分流、模型模式和事务。无需启动 MySQL、Redis 或配置密钥。 |
| `mvn -Pquality verify` | 增加 Spotless 格式检查、应用打包和 JaCoCo 覆盖率报告。 |
| `npm test` | 在 frontend 目录运行。按字节切分 SSE，验证中文、分片、错误、断流与报告统计。 |
| `python scripts/compose.py test` | 从空数据卷验证模拟模式。通过流式、同步、再次流式提交同一问答，核对分片、最终结果、模型尝试次数和数据库记录数。 |
| `python scripts/compose.py test-real` | 用占位密钥验证真实模式可启动，跳过模型调用。 |
| `python scripts/compose.py test-dual` | Python 3.11+、Docker Compose。两台应用共享 Redis、MySQL 和一个本地 HTTP 模拟模型，验证 100 个并发请求的合并、保存和换会话复用。 |
| `python scripts/compose.py test-recovery` | 同样的双实例环境，验证模型拒绝、流式中断、响应超时和 MySQL 拒绝写入。包含一次 20 秒的超时等待。 |

在 Windows 上复现双实例实验，请使用[独立压测脚本和说明](benchmark.md#复现)。若只想对运行中的本地模拟实例发一批相同请求，在 PowerShell 7.2+ 中执行以下命令。默认限流会使部分请求返回 429。

```powershell
$env:DEMO_LOGIN_PASSWORD = Read-Host 'Demo password' -MaskInput
.\scripts\loadtest-evaluate.ps1 -BaseUrl http://127.0.0.1:18080 -Concurrency 50
```

此脚本直接访问指定服务并写入评分记录。指向真实模型实例时可能产生费用。客户端发起时间跨度只能表明请求发出的时间分布，实际合并情况请核对[服务端指标](api.md#可观测性)。

<a id="ci"></a>

## 持续集成与本地复现

[GitHub Actions 工作流](../.github/workflows/ci.yml)配置了推送到 `main`、向 `main` 提出拉取请求和手动运行三个入口。工作流只读取仓库内容，不发布应用或镜像。

### 第一阶段 · Java 与浏览器脚本

```bash
cd frontend
npm ci
npm test
npm run build
cd ..
mvn -B -ntp -Pquality verify
```

CI 使用 JDK 17 和 Node 22，在新工作区先执行 Maven 的 `clean` 阶段。本地如需清理再验证，先确认 `target/` 没有需要保留的文件。普通的 `mvn test` 不加载质量插件。

- Spotless 检查主代码和测试代码。格式与项目的 Google Java Format 1.24.0 AOSP 风格一致，Java 文件统一使用 LF。需要自动修正时运行 `mvn -Pquality spotless:apply`，检查差异后再验证。
- [Spring 启动测试](../src/test/java/com/example/DemoApplicationTests.java)使用 `mock` Profile、临时登录配置和延迟连接的 Redisson 客户端。它验证模型选择、TraceId 和匿名请求拦截。数据库写入与缓存访问由下一阶段验证。
- 测试结果保存在 `target/surefire-reports/`。成功执行质量检查后打开 `target/site/jacoco/index.html` 查看覆盖率。报告统计 Maven 测试执行的代码，不包含独立容器中的请求。当前不设置覆盖率通过阈值。
- CI 将生成的 Surefire XML 与 JaCoCo 报告收集为 `java-reports`，保留 7 天。若构建在测试前失败，先查看失败步骤的日志。

#### 单独复现评分异常

```bash
mvn "-Dtest=AiSingleFlightServiceTest,AiDistributedDedupServiceTest,AiEvaluationStreamTest,AiRecordPersistenceTest" test
```

| 测试 | 重点检查 |
|---|---|
| [进程内合并](../src/test/java/com/example/guard/AiSingleFlightServiceTest.java) | 执行者抛出异常或 `Error` 后，等待者能收到失败，同一键可重新执行。个别等待者超时或中断不会取消共享任务。 |
| [分布式锁](../src/test/java/com/example/guard/AiDistributedDedupServiceTest.java) | 等锁中断时不调用模型，写缓存失败后仍尝试释放自己持有的锁。模型与解锁同时失败时，可从原异常的 `getSuppressed()` 读取解锁异常。 |
| [流式响应](../src/test/java/com/example/guard/AiEvaluationStreamTest.java) | 客户端断开后，其他请求仍能收到完整评分。模型在首个分片后断流时不重试、不缓存、不保存。保存被拒绝、取消或超时时不会发送 `done`。 |
| [异步事务](../src/test/java/com/example/guard/AiRecordPersistenceTest.java) | 写入影响零行时回滚。瞬时失败重试后遇到唯一键冲突，先回滚再查已提交记录，并核对重试和保存计数。 |

这些测试用线程同步控制先后顺序，通过 MockMvc 的 Servlet 回调模拟断开，用可控的 Future 触发保存超时。锁和数据库异常由测试替身注入。真实 Redis、MySQL 下的正常读写由容器测试验证。

### 第二阶段 · 容器集成

```bash
python scripts/compose.py test
python scripts/compose.py test-real
python scripts/compose.py test-dual
python scripts/compose.py test-recovery
```

第一阶段通过后，CI 在独立环境运行以上命令。每次创建临时 Compose 项目、账号和数据卷，使用随机本机端口。模拟测试要求三次提交返回相同评分，首次流有多个 `delta`，缓存命中只返回 `done`，评分阶段只有一次模型尝试，MySQL 只有一行。真实模式检查使用占位密钥验证启动和基础接口，不调用付费模型。

后两条命令分别启动两个应用副本，关闭入口限流，并把 Spring AI 指向测试网络内的模拟模型。运行成功后，CI 将 `target/dual-check.json` 和 `target/recovery-check.json` 分别保存为 `dual-instance-check` 和 `recovery-check`，保留 7 天。正常合并实验见[双实例验证方法](benchmark.md#dual-check)。

<a id="recovery-check"></a>

### 双实例故障恢复

运行 `python scripts/compose.py test-recovery`。[测试脚本](../scripts/test_recovery.py)通过真实 HTTP 调用两个应用副本。脚本检查 TraceId、响应内容、两端 Prometheus 计数增量和模型收包数，并在每一步读取 Redis 缓存键、锁键和 MySQL 中的评分。测试用的故障控制接口只存在于[本地模拟模型](../scripts/benchmark_model.py)。

| 故障 | 首次请求 | 后续请求 |
|---|---|---|
| 模型返回 503 | A 的执行者和 3 个本地等待者均收到 502 | B 拿锁后重新计算成功。A 再提交时命中缓存。A、B 各发起 1 次模型请求，最终保存 1 行 |
| 模型发送首个评分分片后结束连接 | SSE 先收到 `delta`，再收到 `error`，错误码为 `AI_UNAVAILABLE`。不缓存、不写库 | B 重新请求模型，返回完整评分并保存 |
| 模型超过 20 秒仍未响应 | A 返回 504 后测试才放行模型响应。没有自动重发、缓存或新增记录 | B 再提交时重新计算并保存 |
| 测试库拒绝写入 | 完整评分已缓存，SSE 返回 `SAVE_UNCONFIRMED`，没有 `done` | 移除临时约束后，B 在原会话重提时复用评分并保存，A 再次提交时回查同一行 |

报告中 `responses` 记录客户端收到的 HTTP 状态和 SSE 终止事件，`counters` 与 `model_calls` 是本步骤增量，`cached_scores` 和 `saved_sessions` 是当时的累计状态。客户端超时后，远端仍可能完成推理或计费。这个实验只验证本地行为。
