# CONTINUUM usability session (P3-AC-09): record what the participant actually produced.
#   powershell -ExecutionPolicy Bypass -File ops/usability/verify-session.ps1
# Run this AFTER the participant has finished, BEFORE stop-session.ps1 (stopping removes the data).
# It reads the application's own API with the session token and writes usability-session/outcome.txt.
# It reports facts (which rule versions exist, which are active, which people each produced a finding for);
# it does not decide PASS or FAIL and it does not replace the facilitator's observations (help given, time, confusion).

$ErrorActionPreference = 'Stop'
$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$out = Join-Path $root 'usability-session'
$base = (Get-Content (Join-Path $out 'base-url.txt')).Trim()
$token = (Get-Content (Join-Path $out 'token.txt')).Trim()
$headers = @{ Authorization = "Bearer $token" }
$builtIn = @('R-ACCESS-001', 'R-ACCESS-002', 'R-CONTROL-001', 'R-VENDOR-001', 'R-IDENTITY-001')

# The people in the facilitator notes: lines of the form  "Name = <entity id>"
$people = @{}
foreach ($line in Get-Content (Join-Path $out 'facilitator-notes.txt')) {
  if ($line -match '^\s*PERSON\s+(.+?)\s+=\s+([0-9a-f-]{36})\s*$') { $people[$Matches[2]] = $Matches[1] }
}

$rules = Invoke-RestMethod -Headers $headers -Uri "$base/api/v1/intelligence/rules"
$findings = Invoke-RestMethod -Headers $headers -Uri "$base/api/v1/intelligence/findings"

$lines = @()
$lines += 'CONTINUUM usability session: outcome read from the application (facts, not a verdict)'
$lines += ('Read at: ' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'))
$lines += ''
$authored = @($rules | Where-Object { $builtIn -notcontains $_.ruleKey })
$lines += ('Rule versions authored by the participant (not built in): ' + $authored.Count)
foreach ($r in $authored) {
  $lines += ('  ' + $r.ruleKey + ' version ' + $r.version + ' created ' + $r.createdAt + ' state ' + $r.state)
}
$active = @($authored | Where-Object { $_.state -eq 'ACTIVE' })
$lines += ('Authored versions that are ACTIVE: ' + $active.Count)
$lines += ''
$lines += 'Findings by the participant''s rules, and the person each is about:'
$mine = @($findings | Where-Object { $builtIn -notcontains $_.ruleKey })
if ($mine.Count -eq 0) { $lines += '  none' }
foreach ($f in $mine) {
  $who = $people[$f.rootEntityId]
  if (-not $who) { $who = 'a person not in the seeded list: ' + $f.rootEntityId }
  $lines += ('  rule ' + $f.ruleKey + ' -> ' + $who + ' (severity ' + $f.severity + ', finding ' + $f.findingId + ')')
}
$lines += ''
$names = @($mine | ForEach-Object { $people[$_.rootEntityId] } | Sort-Object -Unique)
$lines += ('People the participant''s rules reported: ' + ($names -join ', '))
$lines += 'Expected by the task: Alex Sample only (not Sam Sample, Robin Sample or Kim Sample).'
$lines += ''
$lines += 'The participant must still have read the dry-run report and named what supported the finding and what was unknown (facilitator observation).'
$lines | Set-Content -Path (Join-Path $out 'outcome.txt') -Encoding UTF8
$lines | ForEach-Object { Write-Host $_ }
Write-Host ''
Write-Host ('Saved to ' + (Join-Path $out 'outcome.txt'))
