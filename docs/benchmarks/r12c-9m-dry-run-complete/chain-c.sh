#!/bin/bash
# R12-C: the 9M dry-run ONLY, again against the history loaded by R12-A, reaching PostgreSQL by the Docker VM's own address
# (not through Docker Desktop's localhost port forwarding, which failed under load in R12-A and R12-B) and with no Docker CLI polling.
SRC=/c/Users/ADMIN/Desktop/Continummm
S=/c/Users/ADMIN/AppData/Local/Temp/claude/a5609fa284a3ea5b/36da276d-028f-4974-84d5-649c2d9dc72c/scratchpad
cd "$SRC"
echo "benchmarked commit: $(git rev-parse HEAD)" > scan-output/chain-c-commit.txt
export BENCH_EXTERNAL_DB_SUPERUSER_PASSWORD="$(grep -o 'POSTGRES_PASSWORD=[^"]*' "$S/evidence-fvC-interrupted/container-inspect.json" | head -1 | cut -d= -f2-)"
[ -n "$BENCH_EXTERNAL_DB_SUPERUSER_PASSWORD" ] || { echo "no password" >> scan-output/chain-c.log; exit 2; }
VMIP=$(wsl.exe -d docker-desktop -e sh -c "ip -4 -o addr show eth0" | tr -d '\000' | sed -n 's/.*inet \([0-9.]*\)\/.*/\1/p' | head -1)
export BENCH_EXTERNAL_DB_URL="jdbc:postgresql://$VMIP:50908/continuum"
echo "$VMIP" > scan-output/chain-c-vmip.txt
echo "$(date +%T) start R12-C (db $VMIP:50908)" >> scan-output/chain-c.log
rm -f scan-output/resources-fv9c.txt scan-output/resources-fv9c.txt.stop
bash scan-output/sampler2.sh scan-output/resources-fv9c.txt &
BENCH_IT=FullVolumeDryRunIT bash scan-output/bench.sh fvE ac04-9m-rerun2 -Dbench.events=9000000 -Dbench.days=90 -Dbench.basePersons=100000 \
  -Dbench.parallelism=24 -Dbench.sliceHours=6 -Dcontinuum.database.app.maximum-pool-size=28
if grep -q "BUILD SUCCESS" "$S/fvE/run.log"; then echo "$(date +%T) PASS R12-C" >> scan-output/chain-c.log; RC=0; else echo "$(date +%T) FAIL R12-C" >> scan-output/chain-c.log; RC=1; fi
touch scan-output/resources-fv9c.txt.stop
exit $RC
