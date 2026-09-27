#!/usr/bin/env bash
# Runs BusinessEntityLifecycleServiceTest against a throwaway PostgreSQL container.
# The same test class runs on H2 by default; these two variables switch it to PostgreSQL:
#   SCENARA_LIFECYCLE_PG_TARGET_URL  target database (dropped and recreated by every test)
#   SCENARA_LIFECYCLE_PG_META_URL    metadata database (dropped and recreated by every test)
# To use an existing server instead of Docker, export both variables (two EMPTY, disposable
# databases) and run:  mvn -Dtest=BusinessEntityLifecycleServiceTest test
set -euo pipefail
cd "$(dirname "$0")/../.."
IMAGE="${PG_IMAGE:-postgres:16}"
PORT="${PG_PORT:-55433}"
NAME=scenara-lifecycle-pg

docker rm -f "$NAME" >/dev/null 2>&1 || true
docker run -d --name "$NAME" -e POSTGRES_PASSWORD=lifecycle -p "127.0.0.1:$PORT:5432" "$IMAGE" >/dev/null
trap 'docker rm -f "$NAME" >/dev/null 2>&1 || true' EXIT

# The image restarts once after initialising, so retry until the databases can be created.
for _ in $(seq 1 60); do
  if docker exec "$NAME" psql -U postgres -c "CREATE DATABASE lifet" >/dev/null 2>&1; then break; fi
  sleep 1
done
docker exec "$NAME" psql -U postgres -c "CREATE DATABASE lifem" >/dev/null

export SCENARA_LIFECYCLE_PG_TARGET_URL="jdbc:postgresql://localhost:$PORT/lifet?user=postgres&password=lifecycle"
export SCENARA_LIFECYCLE_PG_META_URL="jdbc:postgresql://localhost:$PORT/lifem?user=postgres&password=lifecycle"
if [ -x ./mvnw ]; then MVN=./mvnw; else MVN=mvn; fi
"$MVN" -q -Dtest=BusinessEntityLifecycleServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
