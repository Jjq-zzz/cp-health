param([string]$BaseUrl = 'http://localhost:8080')

$env:PYTHONIOENCODING = 'utf-8'
[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
& python (Join-Path $PSScriptRoot 'seed_demo.py') --base-url $BaseUrl
exit $LASTEXITCODE
