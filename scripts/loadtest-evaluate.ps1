<#
.SYNOPSIS
    AI 面试平台 · 并发压测脚本

.DESCRIPTION
    对 /interview/evaluate 发起 N 个并发的「相同内容」请求，用于验证三级去重效果。
    预期：无论并发多少，日志中只出现 1 行「我是 leader」，其余均为 follower 或缓存命中。

    零外部依赖：只用 .NET 的 HttpClient，不需要 JMeter / ab / wrk。

    并发实现方式：批量发起异步 HTTP 请求（HttpClient.PostAsync 立即返回），
    随后统一收割。因为每个请求的真实耗时在秒级，而发起间隔只有毫秒级，
    所以这些请求在服务端是真正同时到达的（脚本会打印发起跨度作为证据）。

.PARAMETER Concurrency
    并发数，默认 50。

.PARAMETER BaseUrl
    服务地址，默认 http://localhost:8080。

.PARAMETER Tag
    本次压测的标记，会拼进 sessionId，方便在日志/数据库里定位。默认取当前时间戳。

.PARAMETER Question
    被测问题，默认「请解释 MySQL 索引为什么使用 B+ 树」。

.PARAMETER UserAnswer
    被测回答。并发请求必须完全一致，去重才有意义。

.EXAMPLE
    # 场景一：带限流（验证削峰能力）
    .\loadtest-evaluate.ps1 -Concurrency 50

.EXAMPLE
    # 场景二：关闭限流后（验证纯单飞去重）
    #   先改 application.yaml -> ai.guard.rate-limit.enable: false，重启，然后：
    .\loadtest-evaluate.ps1 -Concurrency 50

.EXAMPLE
    # 场景三：小并发基线
    .\loadtest-evaluate.ps1 -Concurrency 6
#>
param(
    [int]    $Concurrency = 50,
    [string] $BaseUrl     = "http://localhost:8080",
    [string] $Tag         = (Get-Date -Format "HHmmss"),
    [string] $Question    = "请解释 MySQL 索引为什么使用 B+ 树（压测批次 $Tag）",
    [string] $UserAnswer  = "B+ 树非叶子节点只存索引不存数据，单页能放下更多索引项，树高更低，磁盘 IO 更少（压测批次 $Tag）"
)

$ErrorActionPreference = "Stop"

# PowerShell 5.1 默认不加载 System.Net.Http，必须显式引入
Add-Type -AssemblyName System.Net.Http

# 所有并发请求使用完全相同的 question / userAnswer，
# 这样 AiSingleFlightKeyBuilder 算出的 key 才会一致，去重才有意义。
$sessionId = "loadtest_$Tag"

# 预热必须用「每次都不一样的文本」，否则会被 5 分钟结果缓存直接命中，
# 跑到预先存在的 key 上（表现为预热只要 2ms，连接池根本没暖起来）。
$warmupQuestion = "预热问题-$Tag"
$warmupAnswer   = "预热答案-$Tag"

Write-Host "==================================================" -ForegroundColor Cyan
Write-Host " AI 面试平台压测  concurrency=$Concurrency  tag=$Tag" -ForegroundColor Cyan
Write-Host "==================================================" -ForegroundColor Cyan

if ([string]::IsNullOrWhiteSpace($env:DEMO_LOGIN_PASSWORD)) { throw "请先设置 DEMO_LOGIN_PASSWORD" }
Write-Host "`n[1/4] 调用 /user/login 获取 JWT ..." -ForegroundColor Yellow
try {
    $loginResp = Invoke-RestMethod -Method Post -Uri "$BaseUrl/user/login" `
        -Body @{ username = "admin"; password = $env:DEMO_LOGIN_PASSWORD } -TimeoutSec 10
} catch {
    Write-Host "登录失败：$($_.Exception.Message)" -ForegroundColor Red
    Write-Host "请确认服务已启动，且 MySQL / Redis 在运行。" -ForegroundColor Red
    exit 1
}

# 登录接口返回的是裸字符串，例如 "登陆成功，Token:eyJhbGci..."
$token = ($loginResp -split "Token:")[-1].Trim()
if ([string]::IsNullOrWhiteSpace($token) -or $token.Length -lt 20) {
    Write-Host "未能从登录响应中解析出 Token" -ForegroundColor Red
    exit 1
}
Write-Host "      Token 获取成功（长度 $($token.Length)）" -ForegroundColor Green

# ---------- 2. 预热（避免把连接池建立算进压测） ----------
Write-Host "`n[2/4] 预热 1 次 ..." -ForegroundColor Yellow
try {
    Invoke-RestMethod -Method Post -Uri "$BaseUrl/interview/evaluate" `
        -Headers @{ Authorization = "Bearer $token" } `
        -Body @{ sessionId = "warmup_$Tag"; question = $warmupQuestion; userAnswer = $warmupAnswer } `
        -TimeoutSec 90 | Out-Null
    Write-Host "      预热完成" -ForegroundColor Green
} catch {
    Write-Host "预热请求失败（可能 AI Key 未配置或模型超时）：$($_.Exception.Message)" -ForegroundColor Yellow
    Write-Host "继续执行，但结果可能不准。" -ForegroundColor Yellow
}

# ---------- 3. 并发压测 ----------
Write-Host "`n[3/4] 发起 $Concurrency 个并发请求（内容完全相同）..." -ForegroundColor Yellow

# 复用单个 HttpClient：它被设计为长生命周期复用，
# 每次 new 一个会导致 socket 耗尽（TIME_WAIT 堆积）。
$handler = New-Object System.Net.Http.HttpClientHandler
$handler.MaxConnectionsPerServer = $Concurrency + 10   # 不改这个，.NET 默认并发上限会限制住你
$client  = New-Object System.Net.Http.HttpClient($handler)
$client.Timeout = [TimeSpan]::FromSeconds(180)
$client.DefaultRequestHeaders.Authorization =
    New-Object System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", $token)

$uri = "$BaseUrl/interview/evaluate"

# 逐个「发起」异步请求：PostAsync 立即返回 Task，不阻塞，
# 因此这些请求会在极短时间内全部发出（脚本会打印发起跨度）。
$sw        = [System.Diagnostics.Stopwatch]::StartNew()
$tasks     = New-Object System.Collections.ArrayList
$startAt   = New-Object System.Collections.ArrayList
$doneAt    = New-Object System.Collections.ArrayList
$bodyTexts = New-Object System.Collections.ArrayList

for ($i = 1; $i -le $Concurrency; $i++) {
    # .NET 的 FormUrlEncodedContent 需要 IEnumerable<KeyValuePair<string,string>>，
    # 而 PowerShell 的 @{} 是 Hashtable，不能隐式转换，必须显式构造。
    $pairs = New-Object 'System.Collections.Generic.List[System.Collections.Generic.KeyValuePair[String,String]]'
    $pairs.Add([System.Collections.Generic.KeyValuePair[String,String]]::new("sessionId",  $sessionId))
    $pairs.Add([System.Collections.Generic.KeyValuePair[String,String]]::new("question",   $Question))
    $pairs.Add([System.Collections.Generic.KeyValuePair[String,String]]::new("userAnswer", $UserAnswer))
    # 注意用 ::new() 而不是 New-Object：后者的 -ArgumentList 会把 $pairs 展开成 3 个参数。
    $form = [System.Net.Http.FormUrlEncodedContent]::new($pairs)
    [void]$startAt.Add($sw.ElapsedMilliseconds)
    [void]$tasks.Add($client.PostAsync($uri, $form))
    [void]$doneAt.Add($null)
    [void]$bodyTexts.Add($null)
}

$initSpreadMs = ($startAt | Measure-Object -Maximum).Maximum - ($startAt | Measure-Object -Minimum).Minimum
Write-Host ("      $Concurrency 个请求已在 {0} ms 内全部发出" -f $initSpreadMs) -ForegroundColor Green

# 统一收割：轮询检测完成情况，记录每个请求的完成时刻以得到单请求延迟
$pending  = $Concurrency
$deadline = 200000
while ($pending -gt 0 -and $sw.ElapsedMilliseconds -lt $deadline) {
    for ($i = 0; $i -lt $Concurrency; $i++) {
        if ($null -eq $doneAt[$i] -and $tasks[$i].IsCompleted) {
            $doneAt[$i] = $sw.ElapsedMilliseconds
            $pending--
        }
    }
    if ($pending -gt 0) { Start-Sleep -Milliseconds 5 }
}
$wallMs = $sw.ElapsedMilliseconds

# ---------- 4. 统计 ----------
$rows = New-Object System.Collections.ArrayList
for ($i = 0; $i -lt $Concurrency; $i++) {
    $status  = 0
    $preview = ""
    if ($tasks[$i].IsFaulted) {
        $status  = -1
        $preview = $tasks[$i].Exception.GetBaseException().Message
    } elseif ($tasks[$i].IsCompleted) {
        $resp    = $tasks[$i].Result
        $status  = [int]$resp.StatusCode
        $text    = $resp.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        $preview = if ($text.Length -gt 140) { $text.Substring(0, 140) } else { $text }
        $resp.Dispose()
    } else {
        $status  = -2
        $preview = "超时未完成"
    }
    $lat = if ($null -ne $doneAt[$i]) { $doneAt[$i] - $startAt[$i] } else { -1 }
    [void]$rows.Add([PSCustomObject]@{
        Index     = $i + 1
        Status    = $status
        LatencyMs = $lat
        Preview   = $preview
    })
}

Write-Host "`n[4/4] 结果统计" -ForegroundColor Yellow
Write-Host "--------------------------------------------------"

$ok        = @($rows | Where-Object { $_.Status -eq 200 }).Count
$throttled = @($rows | Where-Object { $_.Status -eq 429 }).Count
$gwErr     = @($rows | Where-Object { $_.Status -eq 502 -or $_.Status -eq 503 -or $_.Status -eq 504 }).Count
$failed    = @($rows | Where-Object { $_.Status -lt 0 }).Count
$other     = $Concurrency - $ok - $throttled - $gwErr - $failed

Write-Host ("总请求数     : {0}" -f $Concurrency)
Write-Host ("200 成功     : {0}" -f $ok)        -ForegroundColor Green
Write-Host ("429 限流     : {0}" -f $throttled) -ForegroundColor Yellow
Write-Host ("5xx 护栏拒绝 : {0}" -f $gwErr)     -ForegroundColor Magenta
Write-Host ("连接失败/超时: {0}" -f $failed)    -ForegroundColor Red
if ($other -gt 0) { Write-Host ("其他状态码   : {0}" -f $other) -ForegroundColor Yellow }

$lat = @($rows | Where-Object { $_.LatencyMs -ge 0 } | Select-Object -ExpandProperty LatencyMs | Sort-Object)
if ($lat.Count -gt 0) {
    $pick = {
        param([double]$q)
        $idx = [Math]::Min($lat.Count - 1, [Math]::Floor($lat.Count * $q))
        return $lat[$idx]
    }
    Write-Host ""
    Write-Host ("整体墙钟耗时 : {0} ms（全部请求完成）" -f $wallMs)
    Write-Host ("发起跨度     : {0} ms（越小说明并发越真实）" -f $initSpreadMs)
    Write-Host ("单请求 min   : {0} ms" -f $lat[0])
    Write-Host ("单请求 P50   : {0} ms" -f (& $pick 0.50))
    Write-Host ("单请求 P95   : {0} ms" -f (& $pick 0.95))
    Write-Host ("单请求 P99   : {0} ms" -f (& $pick 0.99))
    Write-Host ("单请求 max   : {0} ms" -f $lat[$lat.Count - 1])
}

Write-Host ""
Write-Host "各状态码分布：" -ForegroundColor Cyan
$rows | Group-Object Status | Sort-Object Name | ForEach-Object {
    Write-Host ("  status {0,-5} : {1} 个" -f $_.Name, $_.Count)
}

# 抽样展示
Write-Host "`n前 3 个响应样本：" -ForegroundColor Cyan
$rows | Select-Object -First 3 | ForEach-Object {
    Write-Host ("  [{0}] status={1} latency={2}ms  {3}" -f $_.Index, $_.Status, $_.LatencyMs, $_.Preview)
}

$client.Dispose()
$handler.Dispose()

# ---------- 5. 与日志/数据库对照的提示 ----------
Write-Host ""
Write-Host "==================================================" -ForegroundColor Cyan
Write-Host " 下一步：核对「真实模型调用次数」" -ForegroundColor Cyan
Write-Host "==================================================" -ForegroundColor Cyan
Write-Host ""
Write-Host "本次 sessionId 标记：$sessionId" -ForegroundColor White
Write-Host ""
Write-Host "① 检查 /actuator/prometheus 指标增量，访问时需携带 Bearer Token。" -ForegroundColor White
Write-Host "   ai_singleflight_total 区分本地执行与等待，ai_cache_total 区分直接命中、锁内命中和未命中。"
Write-Host "   ai_call_attempts_total 记录调用尝试。预热单独计算，供应商接收次数以服务端记录为准。"
Write-Host "② 同一会话同一问答预期仅新增一行，检查 interview_save_total 及数据库记录。" -ForegroundColor White
Write-Host "   SELECT COUNT(*) FROM interview_record WHERE session_id = '$sessionId';" -ForegroundColor Gray
Write-Host "③ 开启限流时，预热、指标查询也会占用用户额度，请按实际窗口检查 429。"
Write-Host "   如需隔离测试并自动核对响应内容、指标和落库，请运行 python scripts/benchmark.py。"
