# Deployment runbook: reviewer demonstration

The public reviewer demonstration runs on the dedicated instance `continuum-reviewer-demo` (`i-0dafbc12a9200bda4`,
ap-south-2, c7i-flex.large, 4 GiB, Amazon Linux 2023), at `https://continuum.gokul.quest`, from the repository checkout
`/opt/continuum`, with the compose project `continuum-demo` (`ops/demo/docker-compose.demo.yml`): PostgreSQL 16.4, the
API (profile `demo`, worker inside), the console and Caddy. Only Caddy publishes ports (80, 443).

**The authenticated product is never deployed here.** Broks Forge runs on another instance and is never touched.

## Normal deployment (automatic)

A push to `main` whose CI passed deploys itself (`docs/CICD_ARCHITECTURE.md`). The host steps, in `ops/deploy/deploy.sh`:

1. Take the deployment lock (`/var/lib/continuum/deploy.lock`).
2. Check the checkout is exactly the commit; check Docker, Compose, buildx, 5 GiB of free disk; warn without swap.
3. Add any new secret variables to `ops/demo/.env` (`ensure-env.sh`: `CONTINUUM_DB_IDENTITY_PASSWORD`,
   `CONTINUUM_TRUST_SIGNING_KEY` for this version); existing values are never changed or printed.
4. Refuse if the database holds a migration this commit does not know (a downgrade).
5. Build the API image, then the console image (sequentially; Maven heap 768 MiB, Node heap 1 GiB).
6. Validate compose; `up -d` (the API restarts: **open demonstration sessions end**; deploy outside review hours).
7. Wait for API readiness (database and its security check, 5 minutes) and console health (2 minutes); check HTTPS
   through Caddy serves the new revision.
8. Record `current`, `previous` and a line in `deployments.log`; keep the 3 newest images; prune build cache.

Never run: `ops/demo/reset-demo.sh`, `docker compose down -v`, `docker volume rm`.

## Manual deployment (break-glass)

Through Session Manager on the instance only:

```sh
sudo -i
cd /opt/continuum
OWNER=$(stat -c %U /opt/continuum)
runuser -u "$OWNER" -- git fetch origin main
runuser -u "$OWNER" -- git checkout --detach <commit on main that passed CI>
bash ops/deploy/deploy.sh <same 40-hex commit>
```

## One-time host preparation (if not yet done)

```sh
# 2 GiB swap (builds on a 4 GiB host)
sudo dd if=/dev/zero of=/swapfile bs=1M count=2048 && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile swap swap defaults 0 0' | sudo tee -a /etc/fstab
# Docker log rotation
echo '{"log-driver":"json-file","log-opts":{"max-size":"10m","max-file":"5"}}' | sudo tee /etc/docker/daemon.json
sudo systemctl restart docker
# The buildx plugin must be present
docker buildx version
```

## Checks after a deployment

- `curl -fsS https://continuum.gokul.quest/api/health` shows the deployed revision.
- `curl -s -o /dev/null -w '%{http_code}' https://continuum.gokul.quest/actuator/health` is not 200 (the API is not
  public).
- `sudo tail -n 20 /var/lib/continuum/deploy.log`; `cat /var/lib/continuum/current`.
- `docker compose -p continuum-demo ps`; `free -m`; `docker stats --no-stream`.
- Start the demo in a browser; the cookie is `Secure; HttpOnly; SameSite=Strict`.

## Signing key of the demonstration

`CONTINUUM_TRUST_SIGNING_KEY` in `ops/demo/.env` (created by `ensure-env.sh`) is the demo's record-signing key. To
rotate: add `CONTINUUM_SECRETS_REFS_TRUSTSIGNING_1_VALUE` and `_1_VERSION: "2"` to the compose environment with a new
key, redeploy; the old key is retired and still verifies.
