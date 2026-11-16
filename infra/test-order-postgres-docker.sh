#!/usr/bin/env bash
# Isolated US-19 fixture database only. No existing DB/volume or business credentials are used.
set -euo pipefail
cd "$(dirname "$0")/.."
qa_dir=$(mktemp -d)
container=''
cleanup() {
  local result=$?
  trap - EXIT
  if [[ -n "$container" ]] && docker inspect "$container" >/dev/null 2>&1; then
    docker rm --force --volumes "$container" >/dev/null || result=1
  fi
  rm -f "$qa_dir/password" || result=1
  rmdir "$qa_dir" || result=1
  exit "$result"
}
trap cleanup EXIT
chmod 700 "$qa_dir"
ORDER_TEST_DB_PASSWORD=$(openssl rand -hex 32)
export ORDER_TEST_DB_PASSWORD
if [[ "${GITHUB_ACTIONS:-}" == true ]]; then echo "::add-mask::$ORDER_TEST_DB_PASSWORD"; fi
printf '%s' "$ORDER_TEST_DB_PASSWORD" > "$qa_dir/password"
chmod 600 "$qa_dir/password"
docker pull postgres:15-alpine
image=$(docker image inspect postgres:15-alpine --format '{{.Id}}')
container=$(docker run --detach --rm --publish '127.0.0.1::5432' \
  --mount "type=bind,source=$qa_dir/password,target=/run/secrets/qa-password,readonly" \
  --env POSTGRES_USER=order_qa_admin --env POSTGRES_DB=order_us19_test \
  --env POSTGRES_PASSWORD_FILE=/run/secrets/qa-password \
  --env POSTGRES_HOST_AUTH_METHOD=scram-sha-256 "$image")
ready=false
for attempt in {1..60}; do
  if docker exec "$container" pg_isready -h 127.0.0.1 -U order_qa_admin -d order_us19_test >/dev/null; then ready=true;break;fi
  sleep 1
done
[[ "$ready" == true ]] || { echo 'Isolated Order PostgreSQL did not become ready' >&2; exit 1; }
binding=$(docker port "$container" 5432/tcp)
[[ "$binding" =~ ^127\.0\.0\.1:([0-9]+)$ ]] || { echo 'Expected loopback QA port' >&2;exit 1; }
export ORDER_TEST_JDBC_URL="jdbc:postgresql://127.0.0.1:${BASH_REMATCH[1]}/order_us19_test"
export ORDER_TEST_DB_USER=order_qa_admin
docker exec "$container" psql -U order_qa_admin -d order_us19_test -tAc 'select version()'
echo "Order QA image: $image"
chmod +x gradlew
./gradlew :order-service:test :order-service:build :order-service:tenantIsolationTest --rerun-tasks --console=plain --max-workers=2 --no-parallel
