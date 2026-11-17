#!/usr/bin/env sh
# Resets the demonstration to an empty database: every visitor sandbox is discarded. Visitors who return start a new
# one. The baseline itself is code (DemoScenario), so there is nothing else to restore.
set -eu
cd "$(dirname "$0")"
docker compose -f docker-compose.demo.yml stop api console
docker compose -f docker-compose.demo.yml rm -f -s postgres db-roles
docker volume rm continuum-demo_pgdata
docker compose -f docker-compose.demo.yml up -d
