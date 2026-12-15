# Render Free showcase: database and backup

Written for the person who would set up the Render Free showcase (prepared, **not deployed**). It covers how the free
PostgreSQL database is used, the one-time role setup, and what "backup" honestly means on the free tier.

Facts about Render are taken from Render's public documentation as read in December 2026. **Re-check them on Render's
pricing and documentation pages before creating anything; if anything now needs payment information, stop.**

## 1. What the free database is

- PostgreSQL, 1 GB storage, one free database per workspace.
- **Expires 30 days after creation.** After expiry it is inaccessible; Render allows 14 days to upgrade and then
  deletes it with everything in it (schema, sandboxes, audit chain, signatures). Upgrading costs money and is not
  allowed here.
- Small: 0.1 CPU and 256 MB of memory (Render's Blueprint documentation, December 2026). Render may restart it for
  maintenance. The local rehearsal did not imitate these limits.
- **No backups and no point-in-time recovery** on the free tier.
- Internal connections from services in the same region, and external connections only from addresses on its access
  control list.

Consequences for CONTINUUM:

- The showcase holds **synthetic data only**. Nothing in it may be needed after 30 days.
- The application's own data protections still apply inside the database: row-level security, append-only tables, the
  hash-chained audit log, signatures and evidence hashes.
- The database is not durable. The design never pretends otherwise, and PostgreSQL is never run inside the web
  service's ephemeral filesystem.

## 2. One-time role setup

CONTINUUM never runs as one all-powerful database user. It needs six login roles (owner for migrations, app, worker,
provisioner, payload, identity) plus a no-login eraser role, created by [ops/db/00-roles.sql](../ops/db/00-roles.sql).
On Render there is no init container, so [ops/render/init-db-roles.sh](../ops/render/init-db-roles.sh) does it once
from your machine:

1. Generate secrets: `ops/render/generate-render-secrets.sh ~/continuum-render-secrets` (outside the repository).
2. In the Render dashboard, add your current public IP address to the database's access control list. The Blueprint
   starts with an empty list, which means no external connections.
3. `RENDER_DB_EXTERNAL_URL='<External Database URL>' ops/render/init-db-roles.sh ~/continuum-render-secrets`
   - **Pre-flight:** it checks the server version (16 or later) and that the Render database user has CREATEROLE.
     It changes nothing if either check fails.
   - It runs `00-roles.sql` with the generated passwords, which must be letters and digits only (checked), and never
     prints them.
   - It checks that no `continuum_*` role can bypass row-level security, create roles or act as superuser.
   Without a local `psql`, run the same script from the official PostgreSQL 16 client image (Docker only):
   `docker run --rm -v "$PWD:/repo:ro" -v ~/continuum-render-secrets:/sec:ro -e RENDER_DB_EXTERNAL_URL='<External Database URL>' postgres:16.4-alpine sh /repo/ops/render/init-db-roles.sh /sec`
4. Remove your IP address from the access control list.
5. Deploy the API. Its migrations run as `continuum_owner`; it then connects as the least-privileged roles, and
   `DatabaseSecurityVerifier` refuses to start if the model is violated.

The script was exercised locally against a PostgreSQL 16 server, using a non-superuser database owner with CREATEROLE
in place of Render's user (see [RENDER_FREE_DEPLOYMENT_GUIDE.md](RENDER_FREE_DEPLOYMENT_GUIDE.md) section 4). Whether
Render's user has CREATEROLE could not be checked without creating a Render database, so this remains the first
pre-flight of a real setup.

### If the pre-flight fails

Stop. Do not edit the application to use a single role, and do not grant the application role ownership or BYPASSRLS:
that would remove the tenant-isolation guarantees the showcase is meant to demonstrate. Record the result in
[FREE_DEPLOYMENT_ASSESSMENT.md](FREE_DEPLOYMENT_ASSESSMENT.md). The showcase then cannot run on Render Free as
designed, and the local presenter stack ([LOCAL_SETUP.md](LOCAL_SETUP.md) section 3) remains the way to demonstrate.

## 3. Backup and restore on the free tier

| Question | Answer |
|---|---|
| Does Render back up the free database? | No |
| Can we take our own backup? | Technically yes: `pg_dump` over the external connection while your address is on the access list, then the encrypted backup tooling in `ops/backup/`. For a showcase with synthetic data there is nothing worth keeping, so the recommendation is **not** to export it |
| What happens at day 30? | The database expires. Render allows one active free database per workspace, so delete the expired one first if Render refuses a second (whether it does was not confirmed). Then create a new free database, run the role setup again, update `CONTINUUM_DB_URL` and the passwords, and redeploy the API. The migrations rebuild the schema, and sandboxes are created fresh |
| Recovery objectives | None are offered. This is not production hosting |

Real backup and restore for a hosted product is described, for local operation, in
[BACKUP_AND_RESTORE.md](BACKUP_AND_RESTORE.md). It needs an off-host, scheduled, retained copy (residual risks R-01 and
R-02), which is outside the ₹0 budget.

## 4. Size

Each sandbox is a small fictional organisation, created as its own tenant. Sandboxes live in the API process: a restart
ends them, but their tenant data stays in the database, because CONTINUUM deletes nothing. `CONTINUUM_DEMO_MAX_SANDBOXES`
(15) limits the sandboxes created **per process lifetime**, and on Render Free the process restarts after every sleep.
So the database grows by one sandbox's data for every demonstration started, across restarts. The measured growth per
sandbox is in [RENDER_FREE_DEPLOYMENT_GUIDE.md](RENDER_FREE_DEPLOYMENT_GUIDE.md) section 4. Watch the database size in the
Render dashboard. If it approaches 1 GB, create a new database (section 3) rather than deleting history by hand.
