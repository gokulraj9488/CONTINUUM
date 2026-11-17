#!/usr/bin/env bash
# wait-healthy.sh <container> <seconds> [<container> <seconds> ...]: waits until each container's health check passes.
set -euo pipefail
while [ $# -ge 2 ]; do
  name="$1"; seconds="$2"; shift 2
  status=""
  for ((i = 0; i < seconds; i += 5)); do
    status="$(docker inspect "$name" --format '{{.State.Health.Status}}' 2>/dev/null || echo missing)"
    [ "$status" = healthy ] && break
    sleep 5
  done
  if [ "$status" != healthy ]; then
    echo "$name is $status after ${seconds}s" >&2
    docker logs --tail 80 "$name" >&2 || true
    exit 1
  fi
  echo "$name is healthy"
done
