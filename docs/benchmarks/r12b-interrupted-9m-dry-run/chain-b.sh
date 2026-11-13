#!/bin/bash
# R12-B: the 9M dry-run ONLY, against the history loaded by R12-A (container peaceful_grothendieck, restart=unless-stopped).
SRC=/c/Users/ADMIN/Desktop/Continummm
S=/c/Users/ADMIN/AppData/Local/Temp/claude/a5609fa284a3ea5b/36da276d-028f-4974-84d5-649c2d9dc72c/scratchpad
cd "$SRC"
echo "benchmarked commit: $(git rev-parse HEAD)" > scan-output/chain-b-commit.txt
export BENCH_EXTERNAL_DB_SUPERUSER_PASSWORD="$(docker inspect peaceful_grothendieck --format '{{range .Config.Env}}{{println .}}{{end}}' | sed -n 's/^POSTGRES_PASSWORD=//p')"
PORT=$(docker port peaceful_grothendieck 5432/tcp | head -1 | sed 's/.*://')
export BENCH_EXTERNAL_DB_URL="jdbc:postgresql://localhost:$PORT/continuum"
echo "$(date +%T) start R12-B (db port $PORT)" >> scan-output/chain-b.log
rm -f scan-output/resources-fv9b.txt scan-output/resources-fv9b.txt.stop
bash scan-output/sampler.sh scan-output/resources-fv9b.txt &
BENCH_IT=FullVolumeDryRunIT bash scan-output/bench.sh fvD ac04-9m-rerun -Dbench.events=9000000 -Dbench.days=90 -Dbench.basePersons=100000 \
  -Dbench.parallelism=24 -Dbench.sliceHours=6 -Dcontinuum.database.app.maximum-pool-size=28
if grep -q "BUILD SUCCESS" "$S/fvD/run.log"; then echo "$(date +%T) PASS R12-B" >> scan-output/chain-b.log; RC=0; else echo "$(date +%T) FAIL R12-B" >> scan-output/chain-b.log; RC=1; fi
touch scan-output/resources-fv9b.txt.stop
exit $RC
