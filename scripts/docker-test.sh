#!/usr/bin/env bash
# Docker test for the Linkora server image.
#
# Builds server/Dockerfile, runs it with throwaway test env (SQLite,
# strong random secret, production mode), then checks:
#   1. GET  /health                       -> 200, status ok, security headers
#   2. POST /api/resolve (SSRF URL)       -> 422 (rejected, no network call)
#   3. POST /api/auth/register + /login   -> tokens issued, /api/me works
#   4. GET  /docs                         -> 404 (disabled in production)
# Also validates server/docker-compose.yml syntax (docker compose config).
# Exits non-zero on the first failure; always tears the container down.
#
# Usage:  bash scripts/docker-test.sh
# Env:    LINKORA_TEST_PORT (default 18099), KEEP_IMAGE=1 to skip image rm.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IMAGE="linkora-server:test"
CONTAINER="linkora-docker-test-$$"
PORT="${LINKORA_TEST_PORT:-18099}"
BASE="http://127.0.0.1:${PORT}"

fail() { echo "FAIL: $*" >&2; exit 1; }
info() { echo "==> $*"; }

command -v docker >/dev/null 2>&1 || fail "docker is not installed"
command -v curl >/dev/null 2>&1 || fail "curl is not installed"

cleanup() {
  docker rm -f "$CONTAINER" >/dev/null 2>&1 || true
  if [ "${KEEP_IMAGE:-0}" != "1" ]; then
    docker image rm -f "$IMAGE" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

# --- 0. compose file must at least parse -----------------------------------
if [ -f "$ROOT/server/docker-compose.yml" ]; then
  info "Validating docker-compose.yml"
  # Dummy values so interpolation succeeds; config -q only checks syntax.
  # compose also wants the env_file to exist, so create a throwaway .env
  # only if the real one is absent (and remove it again right after).
  CREATED_ENV=0
  if [ ! -f "$ROOT/server/.env" ]; then
    printf 'LINKORA_SECRET_KEY=compose-check-secret-key-0123456789abcdef\nPOSTGRES_PASSWORD=compose-check-password\n' \
      > "$ROOT/server/.env"
    CREATED_ENV=1
  fi
  (cd "$ROOT/server" && \
    LINKORA_SECRET_KEY="compose-check-secret-key-0123456789abcdef" \
    POSTGRES_PASSWORD="compose-check-password" \
    docker compose config -q) || { [ "$CREATED_ENV" = "1" ] && rm -f "$ROOT/server/.env"; fail "docker compose config -q failed"; }
  [ "$CREATED_ENV" = "1" ] && rm -f "$ROOT/server/.env"
fi

# --- 1. build ---------------------------------------------------------------
info "Building $IMAGE"
docker build -t "$IMAGE" "$ROOT/server" >/dev/null || fail "docker build failed"

# --- 2. run with test env ---------------------------------------------------
# Production mode + strong secret + SQLite inside the container. No admin
# token: admin endpoints must stay disabled (checked implicitly via docs).
SECRET="$(head -c 48 /dev/urandom | base64 | tr -d '\n/+=' | head -c 48)"
info "Starting container on $BASE"
docker run -d --name "$CONTAINER" \
  -p "127.0.0.1:${PORT}:8000" \
  -e LINKORA_ENV=production \
  -e LINKORA_SECRET_KEY="$SECRET" \
  -e LINKORA_SQLITE_PATH=/tmp/linkora-test.db \
  -e LINKORA_DOWNLOAD_DIR=/tmp/linkora-downloads \
  "$IMAGE" >/dev/null || fail "docker run failed"

# --- 3. wait for /health ----------------------------------------------------
info "Waiting for /health"
for _ in $(seq 1 60); do
  if curl -fsS "$BASE/health" >/dev/null 2>&1; then break; fi
  if [ "$(docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null)" != "true" ]; then
    docker logs "$CONTAINER" >&2 || true
    fail "container exited before becoming healthy"
  fi
  sleep 1
done
HEALTH="$(curl -fsS "$BASE/health")" || fail "/health did not come up in 60s"
echo "$HEALTH" | grep -q '"status"[[:space:]]*:[[:space:]]*"ok"' \
  || fail "/health payload unexpected: $HEALTH"
curl -fsSI "$BASE/health" | grep -qi '^x-content-type-options: nosniff' \
  || fail "security header X-Content-Type-Options missing"
info "/health OK"

# --- 4. SSRF / invalid URL must be rejected ---------------------------------
CODE="$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/api/resolve" \
  -H 'Content-Type: application/json' \
  -d '{"url":"https://169.254.169.254/latest/meta-data/"}')"
[ "$CODE" = "422" ] || fail "SSRF resolve expected 422, got $CODE"
info "SSRF rejection OK"

# --- 5. register + login + /api/me ------------------------------------------
EMAIL="docker-test-$$@example.com"
PASSWORD='Tr0ub4dor&3-horse'
REGISTER="$(curl -fsS -X POST "$BASE/api/auth/register" \
  -H 'Content-Type: application/json' \
  -d "{\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\",\"device_name\":\"Docker Test\"}")" \
  || fail "register failed"
echo "$REGISTER" | grep -q '"access_token"' || fail "register gave no access_token"

LOGIN="$(curl -fsS -X POST "$BASE/api/auth/login" \
  -H 'Content-Type: application/json' \
  -d "{\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\"}")" \
  || fail "login failed"
TOKEN="$(echo "$LOGIN" | sed -n 's/.*"access_token"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p')"
[ -n "$TOKEN" ] || fail "login gave no access_token"

ME="$(curl -fsS "$BASE/api/me" -H "Authorization: Bearer $TOKEN")" \
  || fail "/api/me failed"
echo "$ME" | grep -q "$EMAIL" || fail "/api/me email mismatch: $ME"
info "register/login/me OK"

# --- 6. production hardening -------------------------------------------------
CODE="$(curl -s -o /dev/null -w '%{http_code}' "$BASE/docs")"
[ "$CODE" = "404" ] || fail "/docs expected 404 in production, got $CODE"
CODE="$(curl -s -o /dev/null -w '%{http_code}' "$BASE/api/admin/overview")"
[ "$CODE" = "404" ] || fail "admin overview expected 404 (no token set), got $CODE"
info "production hardening OK"

echo "PASS: docker test (health, SSRF rejection, auth flow, hardening)"
