# CONTINUUM operator console: start the backend environment the console runs against.
# Needs Docker running and JDK 21. Run from the project folder:
#   powershell -ExecutionPolicy Bypass -File ops/console/start-console-env.ps1
# It starts the REAL application with a synthetic tenant (loaded through the real connector contract,
# ingestion, outbox and rule engine), creates one person per role through the real actor
# administration, runs two investigations through the real services, and writes
# console-session/personas.json (bearer tokens: never commit it). It simulates no participant.
# Then, in console/:  npm install; npm run build; npm start   (the console serves on port 3100)

$ErrorActionPreference = 'Stop'
$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$out = Join-Path $root 'console-session'
$log = Join-Path $root 'console-session.log'
Set-Location $root

if (-not $env:JAVA_HOME) { Write-Host 'JAVA_HOME is not set. Point it at a JDK 21.' -ForegroundColor Red; exit 1 }
docker info *> $null
if ($LASTEXITCODE -ne 0) { Write-Host 'Docker is not running.' -ForegroundColor Red; exit 1 }
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
if (Test-Path $log) { Remove-Item -Force $log }

Write-Host 'Starting the console environment (the first start can take a few minutes)...'
$args = @('-B', 'verify', '-Pconsole', '-Dtest=NoSuchTest', '-Dsurefire.failIfNoSpecifiedTests=false',
          '-Dit.test=ConsoleEnvironmentIT', '-Dconsole.out=console-session',
          '-Dspotbugs.skip=true', '-Dspotless.check.skip=true')
$proc = Start-Process -FilePath 'mvn.cmd' -ArgumentList $args -RedirectStandardOutput $log `
        -RedirectStandardError "$log.err" -PassThru -NoNewWindow

$deadline = (Get-Date).AddMinutes(10)
while ((Get-Date) -lt $deadline) {
  if ((Test-Path $log) -and (Select-String -Path $log -Pattern 'CONSOLE ENVIRONMENT READY' -Quiet)) { break }
  if ($proc.HasExited) { Write-Host 'The environment stopped before it was ready. See console-session.log.' -ForegroundColor Red; exit 1 }
  Start-Sleep -Seconds 3
}
if (-not (Select-String -Path $log -Pattern 'CONSOLE ENVIRONMENT READY' -Quiet)) {
  Write-Host 'Timed out waiting for the environment. See console-session.log.' -ForegroundColor Red; exit 1
}
Write-Host 'READY.' -ForegroundColor Green
Write-Host ('API:        ' + (Get-Content (Join-Path $out 'base-url.txt')))
Write-Host ('Sign-in:    ' + (Join-Path $out 'personas.json') + '  (tokens; valid six hours; never commit)')
Write-Host 'Stop it with ops/console/stop-console-env.ps1'
