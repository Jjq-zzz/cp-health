param(
    [ValidateRange(1,65535)][int]$Port = 8080,
    [ValidateSet('demo','test','mysql')][string]$Profile = 'demo',
    [switch]$ResetArchive
)

$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$javaProcess = $null
$logDir = $null
$started = $false
$next = '先运行 scripts/check-ready.ps1，检查 JDK、Maven、数据和端口。'

try {
    & (Join-Path $PSScriptRoot 'check-ready.ps1') -Port $Port
    if ($LASTEXITCODE -ne 0) { throw '前置检查未通过。' }

    $next = '检查 Maven 本地缓存和离线打包输出。请在准备机完成一次打包并保留缓存。'
    Push-Location -LiteralPath $root
    try {
        Write-Host "正在离线打包（profile=$Profile）…"
        $maven = Get-Command mvn -CommandType Application | Select-Object -First 1
        & $maven.Source -o -q -DskipTests package '-Dcp.business.build-name=cp-business-demo'
        if ($LASTEXITCODE -ne 0) { throw "Maven 打包失败，退出码 $LASTEXITCODE。" }
    } finally { Pop-Location }

    if ($ResetArchive) {
        $next = '先停止使用此档案库的应用和查看工具。档案有保留价值时请先导出。'
        if ($Profile -ne 'demo' -or -not [string]::IsNullOrWhiteSpace($env:CP_ARCHIVE_DB) -or
                -not [string]::IsNullOrWhiteSpace($env:SPRING_DATASOURCE_URL)) {
            throw '-ResetArchive 仅可用于默认 demo 档案库。'
        }
        $archive = Join-Path $root 'data/cp-archive.mv.db'
        if ([IO.File]::Exists($archive)) {
            $archiveItem = Get-Item -LiteralPath $archive
            if (($archiveItem.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) {
                throw '默认档案库指向链接，无法按固定文件安全重置。'
            }
            $handle = [IO.File]::Open($archive, 'Open', 'ReadWrite', 'None')
            $handle.Dispose()
            [IO.File]::Delete($archive)
            Write-Host '已删除默认 H2 档案库，启动时将新建空库。'
        } else { Write-Host '默认 H2 档案库尚未创建。' }
    }

    $jar = Join-Path $root 'cp-business/target/cp-business-demo.jar'
    if (-not [IO.File]::Exists($jar)) { throw '找不到 cp-business 可执行 JAR，请检查打包输出和项目版本。' }
    $logDir = Join-Path ([IO.Path]::GetTempPath()) ('cp-demo-' + [Guid]::NewGuid().ToString('N'))
    [void][IO.Directory]::CreateDirectory($logDir)
    $java = Get-Command java -CommandType Application | Select-Object -First 1
    $next = '查看应用日志。重点检查档案文件权限、数据路径、端口和所选 profile。'
    $empty = Join-Path $logDir "stdin.txt"
    [IO.File]::WriteAllText($empty, "")
    $options = @{
        FilePath = $java.Source
        WindowStyle = 'Hidden'
        PassThru = $true
        WorkingDirectory = $root
        ArgumentList = @('-jar', ('"' + $jar + '"'), "--spring.profiles.active=$Profile",
            '--server.address=127.0.0.1', "--server.port=$Port")
        RedirectStandardInput = $empty
        RedirectStandardOutput = Join-Path $logDir 'app.log'
        RedirectStandardError = Join-Path $logDir 'app.err.log'
    }
    $javaProcess = Start-Process @options

    $timer = [Diagnostics.Stopwatch]::StartNew()
    while ($timer.Elapsed.TotalSeconds -lt 60) {
        $javaProcess.Refresh()
        if ($javaProcess.HasExited) { throw "应用已退出，退出码 $($javaProcess.ExitCode)。" }
        $health = $null
        try { $health = Invoke-RestMethod -UseBasicParsing -Uri "http://127.0.0.1:$Port/api/health" -TimeoutSec 1 }
        catch { }
        if ($health.status -eq 'UP' -and -not $javaProcess.HasExited) {
            $started = $true
            Write-Host "首页：http://localhost:$Port/"
            Write-Host "已加载条款：$($health.knowledgeChunks)；llmConfigured=$($health.llmConfigured.ToString().ToLowerInvariant())"
            Write-Host "应用进程 PID：$($javaProcess.Id)；停止命令：Stop-Process -Id $($javaProcess.Id)"
            Write-Host "日志目录：$logDir"
            exit 0
        }
        $remaining = [int][Math]::Max(0, 60000 - $timer.ElapsedMilliseconds)
        if ($remaining -gt 0) { Start-Sleep -Milliseconds ([Math]::Min(300, $remaining)) }
    }
    throw '应用启动后 60 秒内未返回 UP。'
} catch {
    Write-Host ('启动失败：' + $_.Exception.Message) -ForegroundColor Red
    Write-Host "下一步：$next"
    if ($logDir) { Write-Host "日志目录：$logDir" }
    exit 1
} finally {
    if (-not $started -and $javaProcess -and -not $javaProcess.HasExited) {
        Stop-Process -Id $javaProcess.Id -ErrorAction SilentlyContinue
    }
}
