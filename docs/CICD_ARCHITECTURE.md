# CI/CD architecture

Status: **workflows implemented; automatic deployment not yet operational.** It waits for two external steps: the
one-time AWS setup (`ops/aws/setup-deploy-access.sh`) and three GitHub repository variables. Until then, the deploy job
runs, reports "not configured" as a warning and deploys nothing.

## Pipeline

```
change → pull request ─┐
push to any branch ────┴─► ci.yml
                           ├─ backend   mvn -B clean verify (unit, integration, migration upgrade, architecture, SpotBugs)
                           ├─ console   typecheck, lint, unit tests, production build
                           └─ stacks    build both images → Trivy scan (fixable CRITICAL fails)
                                        → reviewer demo from the images + browser tests (09-public-demo)
                                        → isolated product environment from the images + browser tests (20-product)
                       push to main, every job green
                           └─► deploy.yml (reusable, same run, exact ${{ github.sha }})
                                 → newest-commit check → GitHub OIDC → IAM role → SSM document → host deploy.sh
                                 → HTTPS check from the internet: /api/health must report that exact revision
```

- **Only a push to `main` deploys**, and only when `backend`, `console` and `stacks` all succeeded (`needs`). Pull
  requests and other branches run CI only. `deploy.yml` has no other trigger (no manual run), so an untested commit
  cannot be deployed.
- **Exact commit**: the deploy job receives `github.sha` of the run that passed; the SSM document checks that commit is
  on `origin/main`, checks it out detached, and `deploy.sh` refuses if `HEAD` differs. The images are tagged with the
  commit's first 12 characters and labelled with the full revision; the console reports it at `/api/health`.
- **No overlap, no downgrade**: the deploy job's concurrency group `deploy-reviewer-demo` queues deployments; a job
  whose commit is no longer the head of `main` exits without deploying (the newer commit's own run deploys it).
  On the host, `flock` prevents a second deployment, and `deploy.sh` refuses a commit that does not know every
  migration already applied (a downgrade).
- **Failure**: if the new version is not healthy (API readiness including the database security check, console health,
  HTTPS through Caddy serving the new revision), the previous images are started again and the job fails.

## Access to AWS

- GitHub Actions authenticates with **OIDC**; no AWS key is stored anywhere.
- Role `continuum-github-deploy` (ap-south-2) is assumable only by jobs of `gokulraj9488/CONTINUUM` running in the
  GitHub environment `reviewer-demo` (`sub = repo:gokulraj9488/CONTINUUM:environment:reviewer-demo`).
- Its only permissions: `ssm:SendCommand` with the document `Continuum-DeployReviewerDemo` on the instance
  `i-0dafbc12a9200bda4`, and reading command results. No EC2, IAM, S3 or shell access; no SSH; no other instance
  (Broks Forge is never referenced).
- The SSM document's commands are fixed; its only parameter is a 40-hex commit (`allowedPattern`).

## Files

| File | Purpose |
|---|---|
| `.github/workflows/ci.yml` | CI and the gate to deployment |
| `.github/workflows/deploy.yml` | reusable deployment job |
| `ops/aws/setup-deploy-access.sh`, `ops/aws/deploy-document.json` | one-time AWS setup (run by an AWS administrator) |
| `ops/deploy/deploy.sh` | host deployment (lock, preflight, new secrets, migration check, sequential build, start, health, HTTPS, record, prune, rollback) |
| `ops/deploy/ensure-env.sh` | adds secret variables new versions need, never changing or printing existing ones |
| `ops/deploy/rollback.sh` | manual application rollback to a kept image |
| `ops/ci/*` | CI overlay (no TLS proxy) and health wait |
| `ops/product/*` | isolated product environment for CI and developers |

## To make it operational (external, one time)

1. An AWS administrator runs `ops/aws/setup-deploy-access.sh` (read it first).
2. In GitHub, set the repository variables `AWS_DEPLOY_ROLE_ARN`, `CONTINUUM_INSTANCE_ID`, `AWS_REGION` (the script
   prints them). Optionally protect the `reviewer-demo` environment with required reviewers.
3. On the host, make sure the repository at `/opt/continuum` can `git fetch` as its owner without a prompt (a read-only
   deploy key), and that swap and Docker log rotation are configured (`docs/DEPLOYMENT_RUNBOOK.md`).

## Verified so far

- Workflows, compose files and the SSM document parse; every shell script passes `bash -n`.
- Locally, every step of the `stacks` job was executed by hand: both images built, Trivy found no fixable CRITICAL,
  the reviewer demo from the images passed its 6 browser tests and reported the exact revision at `/api/health`, and
  the isolated product environment passed its 4 browser tests.
- **Not observed**: a GitHub Actions run of these workflows, and any deployment through SSM (no authenticated GitHub
  client on the development machine; the AWS connector required re-authentication). `deploy.sh` has not run on the
  instance.
