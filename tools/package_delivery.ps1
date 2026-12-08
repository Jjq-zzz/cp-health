[Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
$env:PYTHONIOENCODING = 'utf-8'
& python (Join-Path $PSScriptRoot 'package_delivery.py')
exit $LASTEXITCODE
