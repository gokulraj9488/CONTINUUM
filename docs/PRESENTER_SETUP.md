# Presenter setup (L1: local, synthetic data, no cost)

One command starts the hardened demonstration stack on your own machine and proves that HTTPS verifies. It is a local
demonstration environment: not hosted, not production, no real data.

```
ops/presenter/start-demo.sh --check          # report prerequisites and configuration; changes nothing
ops/presenter/start-demo.sh --build          # build an image only if it is missing (an existing tag is never rebuilt), create the environment, start, wait, verify
ops/presenter/start-demo.sh                  # start (images already built)
ops/presenter/start-demo.sh --down           # stop; never deletes data or volumes
```

Options: `--tag TAG` (image tag, default `local`), `--port N` (HTTPS port, default `8447`).
Run it from Git Bash, WSL, macOS or Linux. Requirements: Docker with Compose v2 (about 3 GB of memory for the Docker VM), OpenSSL, curl.

## What it does
1. **Checks prerequisites**: docker, compose, openssl, curl, a running daemon, Docker memory, other CONTINUUM stacks running (warned, untouched), the images, the port.
2. **Creates or validates the local environment** in `~/.continuum-presenter` (override with `CONTINUUM_PRESENTER_HOME`; directory mode 700, files 600): random database passwords, the evidence, payload, trust-signing and demonstration-signing keys, the console session secret. **Outside the repository; never commit it.** An existing file is never overwritten; if a variable is missing, it stops and says which.
3. **Starts the hardened stack** (`ops/demo` plus `ops/hardened`) as its own Compose project `continuum-presenter` with its own volume: read-only root file systems, dropped capabilities, no published ports except `127.0.0.1:<port>`.
4. **Waits for health** of the API and the console.
5. **Handles TLS without weakening it.** The proxy issues a certificate from its own local CA. The script reads that CA certificate out of the running proxy (`docker exec ... cat`; the CA lives in a tmpfs, so `docker cp` cannot), prints its SHA-256 fingerprint, and proves the chain with `curl --cacert` (certificate chain, host name and expiry are checked). It then runs a **negative control**: the same request without the CA must be refused, which proves that verification is really on. It does not change your machine's trust store; it prints the exact per-OS command (Windows `certutil -user`, macOS `security`, Linux browser store) so trusting it is your explicit choice. Certificate checks are never disabled. (The one `-k` request in the script only triggers the proxy to create its CA; it reads nothing.)
   - On Windows the bundled curl uses Schannel, which cannot look up revocation for a private CA (none is published). Only in that case the script adds `--ssl-no-revoke` and says so on screen; chain, name and expiry are still verified.
   - Under Git Bash the script converts paths to native form for OpenSSL, Docker and Compose (`cygpath -m`) and fails loudly if a file was not written.
6. **Reports** the URL, `https://localhost:<port>/demo`, and the warning count.

## Fail-safe behaviour
- `--check` changes nothing, not even the environment file.
- It never runs `docker compose down -v`, `volume rm`, `prune`, `system prune` or `rm -rf` on anything but its own temporary key directory.
- It refuses to start when a prerequisite fails or the port is used by something else.
- Use the host name `localhost`, not an IP address: the certificate cannot match an IP and TLS fails without the name.

## Presenting
Open `https://localhost:<port>/demo`, press start (about 3 seconds with the warm pool), and follow the guided tour (docked at the right; "Hide the guided tour" and the demonstration bar reopen it). The walkthrough that is verified automatically is `console/e2e/25-showcase-journey.spec.ts`.
Limits: 6 sandbox starts per hour per address (a deliberate control); a sandbox lasts 2 hours and is lost if the API restarts; the API admits 200 sandboxes until restarted.
