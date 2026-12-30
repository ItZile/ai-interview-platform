# 接口与可观测性

[项目首页](../README.md) · [启动与配置](running.md) · [流式评分时序](architecture.md#score-flow) · [压测报告](benchmark.md)

模拟环境默认使用 `http://127.0.0.1:18080`，真实环境默认使用 `http://127.0.0.1:8080`。可先访问 `GET /ai/mode` 确认模型模式。需要鉴权的接口使用请求头 `Authorization: Bearer <token>`。

## 业务接口

| 方法与路径 | 鉴权 | 请求 | 成功响应 |
|---|---|---|---|
| `GET /ai/mode` | 否 | 无 | JSON 字符串 `"MOCK"` 或 `"REAL"` |
| `POST /user/login` | 否 | 表单 `username`、`password` | 文本，取 `Token:` 后的 JWT |
| `GET /demo/resume.pdf` | 是 | 仅模拟模式 | 示例 PDF |
| `POST /resume/upload` | 是 | `multipart/form-data`，文件字段 `file`，可选 `role`、`level`、`focus`、`count` | 题目文本 |
| `POST /resume/analyze` | 是 | 文件字段 `file` | 本地提取的技术词、项目原文和建议方向 |
| `POST /ai/follow-up` | 是 | 表单 `sessionId`、`question`、`answer`、`message` | SSE 事件 `delta`、`done`、`error`，数据为含 `text` 的对象 |
| `POST /interview/reports` | 是 | 报告 JSON 和 `X-Workspace` | 同会话覆盖更新，返回布尔值 |
| `GET /interview/reports` | 是 | `X-Workspace`，页码 `page` 从 1 开始 | `reports` 和 `more`，每页最多 5 份 |
| `DELETE /interview/reports/{session}` | 是 | `X-Workspace` | 是否删除该报告 |
| `GET /interview/metrics` | 演示管理员 | 无 | 当前实例出题、评分与落库指标 |
| `POST /interview/evaluate` | 是 | 评分表单 | JSON 对象，`data` 为评分 JSON 字符串 |
| `POST /interview/evaluate/stream` | 是 | 评分表单 | 具名 SSE 事件 |
| `GET /ai/stream` | 是 | 查询参数 `sessionId`、`message` | SSE 文本流 |

默认配置为 Java 后端、校招、综合面试、3 题。可用值参见 [InterviewPlan](../src/main/java/com/example/model/InterviewPlan.java)。计时只在浏览器进行。模型返回非标准编号时，页面保留无法拆分的原文，题量以识别结果为准。

评分接口接收 `application/x-www-form-urlencoded` 表单。请传入 `question`、`userAnswer` 和 `sessionId`。省略会话 ID 时使用 `default`。显式传入空白 ID 或超过 64 个字符时返回 HTTP 400。浏览器每次成功上传简历后生成新会话 ID。

## 观察一条评分流

先[启动本地模拟服务](running.md)，再在 PowerShell 7.2+ 运行下列命令。按提示输入本地 `.env.mock` 中的演示密码。示例会在演示数据库保存一条评分。

```powershell
$base = 'http://127.0.0.1:18080'
if ((Invoke-RestMethod "$base/ai/mode") -ne 'MOCK') { throw 'Expected MOCK mode' }
$login = Invoke-RestMethod -Method Post -Uri "$base/user/login" -Body @{
    username = 'admin'
    password = Read-Host 'Demo password' -MaskInput
}
if ($login -notmatch 'Token:(.+)$') { throw 'Login failed' }
$headers = @{ Authorization = "Bearer $($Matches[1].Trim())" }
$form = @{
    sessionId = [guid]::NewGuid().ToString()
    question = 'How would you protect a hot Redis key?'
    userAnswer = 'Use a lock to avoid 100 simultaneous database reads.'
}
$response = Invoke-WebRequest -Method Post -Uri "$base/interview/evaluate/stream" -Headers $headers -Body $form
$response.Content
```

该命令等待流结束后打印完整事件。要逐段观察预览，请使用浏览器页面。保留相同的 `$form` 重复最后两行，可以观察结果复用。请求命中缓存时可能只有 `done`。

| 事件 | 数据字段 | 页面行为 |
|---|---|---|
| `delta` | `text`，评分 JSON 的一段原始文本 | 按顺序拼接，只做预览 |
| `done` | `technicalScore`、`expressionScore`、`logicScore`、`suggestion` | 显示已确认保存的评分，替换预览 |
| `error` | `code`、`message` | 显示错误，结束本次接收 |

三个分数必须是 1 至 10 的整数，建议不能为空。若连接关闭前没有收到终止事件，页面会提示中断。详见[题目与评分流解析](../frontend/src/stream.ts)、[页面交互](../frontend/src/store.ts)和[分片测试](../frontend/test/stream.test.ts)。

浏览器在同一轮面试中复用 `sessionId`，每次评分只提交选中题目的正文和对应回答。无法可靠拆分的题目会保留为整段。练习记录仅展示当前页面收到有效 `done` 的答案，同一会话同题的相同回答重复提交只保留一条。刷新或退出登录会清空本页记录，主动保存的历史报告须在同一浏览器登录后单独查看。

## 报告存储

[前端归档请求](../frontend/src/archive.ts)把浏览器生成的 32 字节随机值编码为 64 位十六进制字符串，作为 `X-Workspace` 发送。不要分享此值。服务端按 JWT 用户、模型模式和工作区摘要隔离报告。共享演示账号无法隔离同一浏览器配置下的不同使用者。

报告包含 `session`、`started` 和 `entries`。每题提交序号、题目、回答、评分时间和收藏标志。服务端用会话及问答重新计算业务幂等键，从评分记录回查已保存的分数和建议，不采信浏览器提交的分数。删除报告不会删除异步评分记录或 Redis 对话。报告均分取每道题当前回答已确认的三个分数等权平均，乘以 10 后四舍五入。用时从出题完成到参与统计的最后一次新评分，包含中途离开页面的时间。

## 失败时如何处理

| 位置 | 返回 | 排查建议 |
|---|---|---|
| 登录 | 密码错误时返回文本，可能仍为 HTTP 200 | 检查是否存在 `Token:`，确认使用了对应环境的密码 |
| 鉴权与入口限流 | 401 或 429 | 检查 JWT，遇到 429 按 `Retry-After` 等待 |
| 上传与会话校验 | 400 | 检查 PDF 是否含可提取文本及会话 ID 是否有效 |
| 同步评分、出题或建流前 | 模型不可用 502，熔断或过载 503，超时 504 | 结合 TraceId 核对调用与拒绝计数 |
| 已建立评分流 | `error`，携带模型错误码或 `EVALUATION_FAILED` | 放弃不完整的预览 |
| 保存未确认 | 同步接口 503，评分流 `SAVE_UNCONFIRMED` | 后台事务可能继续。用原用户、会话、问题和回答重提 |

部分通用异常由[全局异常处理器](../src/main/java/com/example/handler/GlobalExceptionHandler.java)封装为业务错误，HTTP 状态可能仍为 200。同步调用还需检查响应体中的 `code`，流式调用需检查终止事件。

## 可观测性

`GET /actuator/health` 匿名返回聚合状态。其他管理接口需要有效 JWT。使用上面的 `$base` 和 `$headers` 可读取指标。

```powershell
Invoke-RestMethod "$base/actuator/health"
Invoke-RestMethod "$base/actuator/metrics/ai_call_latency" -Headers $headers
$metrics = Invoke-WebRequest "$base/actuator/prometheus" -Headers $headers
$metrics.Content -split "\n" | Where-Object { $_ -match '^(ai_|interview_save_)' }
```

| 指标 | 如何解读 |
|---|---|
| `ai_singleflight_total` | 按阶段和角色区分本地执行者 `leader` 与等待者 `follower` |
| `ai_cache_total` | `hit` 为直接命中，`lock_hit` 为拿锁后命中，`miss` 为需要计算，`lock_timeout` 为等锁超时 |
| `ai_lock_attempts_total` | 按阶段记录首次查缓存未命中后发起的加锁尝试，包括立即获锁、等待后获锁、超时和中断。直接命中缓存或在进程内合并时不增加 |
| `ai_lock_waits_total` | 即时尝试未获得锁，进入限时等锁的次数。包含随后成功、超时或中断的请求 |
| `ai_call_total` | 按阶段和最终结果计数，一次受保护的调用可包含多次尝试 |
| `ai_call_attempts_total` | 模型工作线程实际开始执行的次数，包含连接失败 |
| `ai_call_latency` | 调用保护范围内的耗时，包含重试，不含前置等锁和后续确认保存 |
| `interview_save_total` | `inserted` 新增成功、`duplicate` 已回查到评分、`failed` 异步保存失败 |
| `interview_save_retries_total` | 瞬时写入错误触发的额外尝试次数 |

比较压测前后的增量，双实例按相同标签求和。等待次数以 `ai_lock_waits_total` 为准，锁内命中次数只统计拿锁后读到缓存的请求。模型调用尝试也不能当成供应商计费次数。

`/actuator/metrics/ai_call_latency` 展示次数、总时间和最大值。Prometheus 端点还提供单实例 P50、P95、P99。当前配置关闭直方图，单实例分位数不能直接取平均。压测报告使用客户端逐请求耗时计算分位数。

[TraceIdFilter](../src/main/java/com/example/filter/TraceIdFilter.java) 读取或生成 `X-Trace-Id`，回写响应头。[MdcTaskDecorator](../src/main/java/com/example/config/MdcTaskDecorator.java) 在提交时复制 MDC，任务结束后恢复工作线程原有上下文。排查时用响应头里的请求 ID 关联评分、模型调用和保存日志。
