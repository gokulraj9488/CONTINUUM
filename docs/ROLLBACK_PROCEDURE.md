# Rollback procedure

## Principles

- **Application rollback only.** Database migrations are forward-only and are **never reversed** automatically or
  manually. Every migration is additive (new schemas, tables, triggers, functions, rows of policy templates), and
  Flyway ignores applied migrations newer than the running code, so the previous application version runs on the newer
  schema.
- **Never** run `ops/demo/reset-demo.sh`, `docker compose down -v` or `docker volume rm` as part of a rollback.
- The previous images are kept on the host (the three newest, plus the current and previous tags).

## Automatic rollback

`ops/deploy/deploy.sh` starts the previous images again when the new version does not become healthy (API readiness
including the database security check, console health, HTTPS serving the new revision). The deployment job then fails,
and `deployments.log` records `ROLLED_BACK` (or `FAILED_ROLLBACK`).

## Manual rollback

```sh
sudo -i
cd /opt/continuum
cat /var/lib/continuum/previous             # the previous image tag
bash ops/deploy/rollback.sh                 # or: bash ops/deploy/rollback.sh <tag>
```

The script takes the deployment lock, starts the API and console from the kept images, and prints their health. The
checkout is not changed; the next CI-approved push to `main` deploys forward again.

## Known effects of rolling back over V025 to V028

- The tables and triggers of V025 to V028 remain. The V027 triggers keep adding `trust.signature.requested` and
  `trust.decision.capture` outbox events, which a version older than V027 has no handler for: those events fail and
  end as DEAD after five attempts (logged). They do no harm and are signed when the newer version returns only if they
  are re-queued; records written while an older version ran remain unsigned. Prefer rolling forward.
- An older version does not read identity, trust or AI-credential data; nothing is lost.

## Database problems (forward recovery)

- A migration fails: Flyway marks it failed and the API refuses to start; the deployment rolls back to the previous
  images, which do not need the failed migration. Fix with a **new** migration; never edit or delete an applied one.
  If a failed migration left partial objects, an operator repairs it with `flyway repair` after removing them by hand,
  with a recorded change.
- Data loss: the reviewer demonstration's data is disposable (the baseline is code). For the product, backups and a
  tested restore are prerequisites of production (`docs/PRODUCTION_READINESS.md`).

## Triggers for a manual rollback

Readiness not UP within 5 minutes; console unhealthy; the certificate not served; the demo cannot start a sandbox;
the API reachable from outside; host memory exhausted (swap thrashing, OOM kills).
