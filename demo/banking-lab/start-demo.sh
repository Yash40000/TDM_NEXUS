#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
jar="$PWD/nexus-bank-lab.jar"
if [[ ! -f "$jar" ]]; then
  jar="$PWD/target/nexus-bank-lab-1.0.0.jar"
  if [[ ! -f "$jar" ]]; then mvn -q verify; fi
fi
mkdir -p data logs
for mode in bank studio; do
  port=19091; extra=()
  if [[ "$mode" == studio ]]; then port=19092; else extra=(--lab.jdbc-enabled=true); fi
  if curl -fsS "http://127.0.0.1:$port/api/health" >/dev/null 2>&1; then echo "Port $port already running; not starting a duplicate"; continue; fi
  nohup "$JAVA" -Xmx256m -jar "$jar" "--lab.mode=$mode" "--server.port=$port" "--spring.datasource.url=jdbc:h2:file:./data/$mode;DB_CLOSE_ON_EXIT=FALSE" "${extra[@]}" >"logs/$mode.out.log" 2>"logs/$mode.err.log" &
  echo $! >"logs/$mode.pid"
  ready=false
  for i in {1..60}; do if curl -fsS "http://127.0.0.1:$port/api/health" >/dev/null; then ready=true; break; fi; sleep 1; done
  if [[ "$ready" != true ]]; then echo "Startup failed; see logs/$mode.err.log"; exit 1; fi
done
echo 'Bank http://127.0.0.1:19091 | Workbench http://127.0.0.1:19092'
