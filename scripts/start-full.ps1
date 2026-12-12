param(
    [int]$GatewayPort = 18184,
    [int]$BusinessPort = 8081,
    [int]$AgentPort = 20880,
    [int]$MySqlPort = 13306,
    [int]$KafkaPort = 19092,
    [switch]$SkipBuild
)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $project
$logs = Join-Path $project 'cp-business/target/full'
New-Item -ItemType Directory -Force -Path $logs | Out-Null
$env:CP_MYSQL_PORT = "$MySqlPort"
$env:CP_KAFKA_PORT = "$KafkaPort"
if (-not $env:CP_MYSQL_PASSWORD) { $env:CP_MYSQL_PASSWORD = 'cp-local-app' }
$env:CP_MYSQL_USER = 'cp_dev'
$env:CP_MYSQL_URL = "jdbc:mysql://127.0.0.1:$MySqlPort/cp_health?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=UTF-8"
$env:CP_KAFKA_BOOTSTRAP = "127.0.0.1:$KafkaPort"
$env:CP_DUBBO_REGISTRY = 'nacos://127.0.0.1:8848'
$env:CP_DUBBO_CONFIG_CENTER = $env:CP_DUBBO_REGISTRY
$env:CP_BUSINESS_URL = "http://127.0.0.1:$BusinessPort"
foreach ($key in 'CP_LLM_API_KEY', 'CP_LLM_BASE_URL', 'CP_LLM_MODEL') {
    if (-not [Environment]::GetEnvironmentVariable($key)) {
        $configuredValue = [Environment]::GetEnvironmentVariable($key, 'User')
        if ($configuredValue) { [Environment]::SetEnvironmentVariable($key, $configuredValue) }
    }
}

function Start-ServiceProcess($Name, $Jar, $ServiceArguments) {
    $options = @{
        FilePath = 'java.exe'
        ArgumentList = @('-Dfile.encoding=UTF-8', '-jar', ('"' + $Jar + '"')) + $ServiceArguments
        WorkingDirectory = $project
        RedirectStandardOutput = Join-Path $logs "$Name.log"
        RedirectStandardError = Join-Path $logs "$Name.err.log"
        WindowStyle = 'Hidden'
        PassThru = $true
    }
    Start-Process @options
}

function Wait-LocalPort([int]$Port, $Process) {
    foreach ($attempt in 1..60) {
        if ($Process.HasExited) { throw "服务已退出，请检查 $logs 下的日志。" }
        $client = [System.Net.Sockets.TcpClient]::new()
        try {
            $connection = $client.ConnectAsync('127.0.0.1', $Port)
            if ($connection.Wait(300) -and $client.Connected) { return }
        } catch {
            # 启动期间端口可能尚未监听。
        } finally { $client.Dispose() }
        Start-Sleep -Seconds 1
    }
    throw "等待端口 $Port 启动超时。"
}

if (-not $SkipBuild) {
    mvn -B package '-Dcp.business.build-name=cp-business-full'
    if ($LASTEXITCODE -ne 0) { throw 'Maven 构建失败。' }
}

$businessJar = Join-Path $project 'cp-business/target/cp-business-full.jar'
$gatewayJar = Join-Path $project 'cp-gateway/target/cp-gateway-0.1.0-SNAPSHOT.jar'
foreach ($jar in $businessJar, $gatewayJar) {
    if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw "找不到启动包 $jar。" }
}
docker compose --profile full up -d --wait --wait-timeout 180
if ($LASTEXITCODE -ne 0) { throw '完整形态的中间件启动失败。' }

$started = @()
try {
    $agent = Start-ServiceProcess 'agent' $businessJar @('--spring.profiles.active=agent-provider', "--dubbo.protocol.port=$AgentPort")
    $started += $agent
    Wait-LocalPort $AgentPort $agent
    $business = Start-ServiceProcess 'business' $businessJar @('--spring.profiles.active=distributed,mysql', "--server.port=$BusinessPort", '--server.address=127.0.0.1', '--cp.agent.rpc-url=')
    $started += $business
    Wait-LocalPort $BusinessPort $business
    $gateway = Start-ServiceProcess 'gateway' $gatewayJar @("--server.port=$GatewayPort", '--server.address=127.0.0.1')
    $started += $gateway
    Wait-LocalPort $GatewayPort $gateway
    $health = Invoke-RestMethod -Uri "http://127.0.0.1:$GatewayPort/api/health" -TimeoutSec 10
    if ($health.status -ne 'UP') { throw '统一入口健康检查失败。' }
    Write-Host "完整形态已启动。入口 http://127.0.0.1:$GatewayPort"
    Write-Host "日志目录 $logs"
    Write-Host '按 Ctrl+C 停止当前脚本拉起的 Java 进程。'
    while (-not ($started | Where-Object HasExited)) { Start-Sleep -Seconds 2 }
    throw "有服务意外退出，请检查 $logs 下的日志。"
} finally {
    foreach ($service in $started) {
        if (-not $service.HasExited) { Stop-Process -InputObject $service }
    }
}
