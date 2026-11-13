# CONTINUUM usability session (P3-AC-09): stop the session environment.
#   powershell -ExecutionPolicy Bypass -File ops/usability/stop-session.ps1
# Run ops/usability/verify-session.ps1 FIRST: stopping removes the database.

$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$out = Join-Path $root 'usability-session'
if (-not (Test-Path $out)) {
  Write-Host 'There is no usability-session folder; nothing to stop.'
  exit 0
}
New-Item -ItemType File -Force -Path (Join-Path $out 'STOP') | Out-Null
Write-Host 'Stop requested. The application shuts down within a few seconds and its database is removed.'
