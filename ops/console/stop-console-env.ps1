# Stops the console environment: the application shuts down when it sees the STOP file.
$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$out = Join-Path $root 'console-session'
if (Test-Path $out) { New-Item -ItemType File -Force (Join-Path $out 'STOP') | Out-Null; Write-Host 'Stop requested.' }
else { Write-Host 'No console environment folder found.' }
