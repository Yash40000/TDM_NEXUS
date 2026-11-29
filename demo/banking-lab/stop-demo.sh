#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
for mode in studio bank; do
  if [[ ! -f "logs/$mode.pid" ]]; then continue; fi
  pid=$(cat "logs/$mode.pid")
  command=$(ps -p "$pid" -o args= || true)
  if [[ -n "$command" ]]; then
    if [[ "$command" != *"$PWD/"* || "$command" != *"--lab.mode=$mode"* ]]; then echo "Refusing unrelated PID $pid"; exit 1; fi
    kill "$pid"
  fi
  rm -- "logs/$mode.pid"
done
