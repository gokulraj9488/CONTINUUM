#!/bin/bash
# usage: sampler2.sh <outfile> ; no Docker CLI. Docker VM CPU/memory through wsl, JVM through PowerShell, every 30 s until <outfile>.stop exists
OUT=$1
while [ ! -f "$OUT.stop" ]; do
  echo "== $(date +%T)" >> "$OUT"
  wsl.exe -d docker-desktop -e sh -c "head -1 /proc/stat; free -m | sed -n 2p; cat /proc/loadavg" 2>/dev/null | tr -d '\000' >> "$OUT"
  powershell -NoProfile -Command "Get-Process java | ForEach-Object { 'java pid='+\$_.Id+' cpuSec='+[int]\$_.CPU+' wsMB='+[int](\$_.WorkingSet64/1MB) }" >> "$OUT" 2>/dev/null
  sleep 30
done
