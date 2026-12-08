param([ValidateRange(1,65535)][int]$Port = 8080)

$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))

function Read-NativeOutput([string]$command, [string]$argument) {
    $ErrorActionPreference = 'Continue'
    $lines = @(& $command $argument 2>&1)
    if ($LASTEXITCODE -ne 0) { throw "命令 $command 执行失败。请检查 PATH 和 JAVA_HOME。" }
    return ($lines -join [Environment]::NewLine)
}

try {
    $java = Get-Command java -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $java) { throw '缺少 Java。请安装 JDK 17 或更高版本，并把 bin 目录加入 PATH。' }
    $version = Read-NativeOutput $java.Source '-version'
    if ($version -notmatch '(?i)\bversion\s+"(?:1\.)?(\d+)') {
        throw '无法识别 Java 版本，请运行 java -version 并检查 PATH。'
    }
    $major = [int]$Matches[1]
    if ($major -lt 17) { throw "当前 Java 为 $major。请将 JAVA_HOME 和 PATH 切换到 JDK 17 或更高版本。" }
    Write-Host "通过：Java $major"

    $maven = Get-Command mvn -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $maven) { throw '缺少 Maven。请安装 Maven，将 bin 加入 PATH，并检查 JAVA_HOME。' }
    $version = Read-NativeOutput $maven.Source '-v'
    if ($version -notmatch 'Apache Maven\s+([0-9.]+)') { throw '无法识别 Maven 版本，请检查 mvn -v。' }
    Write-Host "通过：Maven $($Matches[1])"

    foreach ($relative in @('data/params.json','data/standards')) {
        $path = Join-Path $root $relative
        $exists = if ($relative.EndsWith('.json')) { [IO.File]::Exists($path) } else { [IO.Directory]::Exists($path) }
        if (-not $exists) { throw "缺少 $relative。请从本项目交付包恢复文件或目录后重试。" }
        Write-Host "通过：$relative"
    }

    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, $Port)
    try { $listener.Start() }
    catch { throw "本地端口 $Port 不可绑定。请关闭占用程序，或使用 -Port 8081 更换端口。" }
    finally { $listener.Stop() }
    Write-Host "通过：端口 $Port 可用"
    $state = if ([string]::IsNullOrWhiteSpace($env:CP_LLM_API_KEY)) { '未配置' } else { '已配置' }
    Write-Host "CP_LLM_API_KEY：$state"
    Write-Host '就绪检查通过。离线 Maven 缓存将在打包阶段验证。'
    exit 0
} catch {
    Write-Host ("检查未通过：" + $_.Exception.Message) -ForegroundColor Red
    exit 1
}
