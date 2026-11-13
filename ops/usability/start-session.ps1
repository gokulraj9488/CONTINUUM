# CONTINUUM usability session (P3-AC-09): start the session environment.
# Run this on the facilitator's machine, from the project folder. Needs Docker running and JDK 21.
#   powershell -ExecutionPolicy Bypass -File ops/usability/start-session.ps1
# It starts the real application with a synthetic tenant, waits until it is ready, and prints where the
# participant's files are. It simulates no participant and records no result.

$ErrorActionPreference = 'Stop'
$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$out = Join-Path $root 'usability-session'
$log = Join-Path $root 'usability-session.log'
Set-Location $root

if (-not $env:JAVA_HOME) {
  Write-Host 'JAVA_HOME is not set. Point it at a JDK 21 and run again.' -ForegroundColor Red
  exit 1
}
docker info *> $null
if ($LASTEXITCODE -ne 0) {
  Write-Host 'Docker is not running. Start Docker Desktop and run again.' -ForegroundColor Red
  exit 1
}
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
if (Test-Path $log) { Remove-Item -Force $log }

Write-Host 'Starting the session environment. The first start can take two to three minutes...'
$args = @('-B', 'verify', '-Pusability', '-Dtest=NoSuchTest', '-Dsurefire.failIfNoSpecifiedTests=false',
          '-Dit.test=UsabilitySessionEnvironmentIT', '-Dusability.out=usability-session',
          '-Dspotbugs.skip=true', '-Dspotless.check.skip=true')
$proc = Start-Process -FilePath 'mvn.cmd' -ArgumentList $args -RedirectStandardOutput $log `
        -RedirectStandardError "$log.err" -PassThru -NoNewWindow

$deadline = (Get-Date).AddMinutes(10)
while ((Get-Date) -lt $deadline) {
  if (Test-Path $log) {
    if (Select-String -Path $log -Pattern 'USABILITY SESSION ENVIRONMENT READY' -Quiet) { break }
  }
  if ($proc.HasExited) {
    Write-Host 'The environment stopped before it was ready. See usability-session.log.' -ForegroundColor Red
    exit 1
  }
  Start-Sleep -Seconds 3
}
if (-not (Select-String -Path $log -Pattern 'USABILITY SESSION ENVIRONMENT READY' -Quiet)) {
  Write-Host 'Timed out waiting for the environment. See usability-session.log.' -ForegroundColor Red
  exit 1
}

Write-Host ''
Write-Host 'READY.' -ForegroundColor Green
Write-Host ('Application:           ' + (Get-Content (Join-Path $out 'base-url.txt')))
Write-Host ('Give the participant:  ' + (Join-Path $out 'participant-collection.json') + '  and  docs/RULE_AUTHORING_GUIDE.md  and  docs/usability/PARTICIPANT_TASK_CARD.md')
Write-Host ('Facilitator only:      ' + (Join-Path $out 'facilitator-notes.txt'))
Write-Host 'The token in the collection is valid for three hours.'
Write-Host 'When the session ends, run ops/usability/verify-session.ps1, then ops/usability/stop-session.ps1.'
