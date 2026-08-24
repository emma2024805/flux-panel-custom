#!/usr/bin/env bash
set -Eeuo pipefail

cd "${1:-release/bundle}"
COMPOSE=(docker compose -f docker-compose-release.yml)

cleanup() {
  "${COMPOSE[@]}" down --volumes --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

cat > .env <<EOF
COMPOSE_PROJECT_NAME=flux-panel-release-smoke
DB_NAME=flux_smoke
DB_USER=flux_smoke
DB_PASSWORD=$(openssl rand -hex 20)
JWT_SECRET=$(openssl rand -hex 32)
FRONTEND_PORT=17366
BACKEND_PORT=17365
EOF
set -a
source .env
set +a

"${COMPOSE[@]}" up -d mysql
for _ in $(seq 1 60); do
  state="$(docker inspect -f '{{.State.Health.Status}}' flux-custom-mysql 2>/dev/null || true)"
  test "$state" = healthy && break
  sleep 2
done
test "$(docker inspect -f '{{.State.Health.Status}}' flux-custom-mysql)" = healthy

now="$(date +%s%3N)"
docker exec flux-custom-mysql mysql -u root -p"$DB_PASSWORD" "$DB_NAME" \
  -e "INSERT INTO vite_config (name,value,time) SELECT 'ip','127.0.0.1:17365',$now WHERE NOT EXISTS (SELECT 1 FROM vite_config WHERE name='ip'); UPDATE vite_config SET value='127.0.0.1:17365',time=$now WHERE name='ip';"

"${COMPOSE[@]}" up -d
for _ in $(seq 1 60); do
  state="$(docker inspect -f '{{.State.Health.Status}}' flux-custom-backend 2>/dev/null || true)"
  test "$state" = healthy && break
  sleep 2
done
test "$(docker inspect -f '{{.State.Health.Status}}' flux-custom-backend)" = healthy

for _ in $(seq 1 30); do
  code="$(curl -sS -o /tmp/flux-smoke.json -w '%{http_code}' \
    -X POST http://127.0.0.1:17366/api/v1/config/get \
    -H 'Content-Type: application/json' -d '{"name":"ip"}' || true)"
  test "$code" = 200 && break
  sleep 1
done
test "$code" = 200

python3 - <<'PY'
import json
import urllib.request

base = 'http://127.0.0.1:17366/api/v1/'

def post(path, data, token=''):
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = token
    request = urllib.request.Request(
        base + path,
        data=json.dumps(data).encode(),
        headers=headers,
        method='POST',
    )
    return json.loads(urllib.request.urlopen(request).read())

login = post('user/login', {'username': 'admin_user', 'password': 'admin_user'})
assert login['code'] == 0, login
token = login['data']['token']
created = post('node/create', {
    'name': 'release-smoke',
    'ip': '127.0.0.1',
    'serverIp': '127.0.0.1',
    'portSta': 1000,
    'portEnd': 65535,
}, token)
assert created['code'] == 0, created
nodes = post('node/list', {}, token)
node_id = next(node['id'] for node in nodes['data'] if node['name'] == 'release-smoke')
command = post('node/install', {'id': node_id}, token)
assert command['code'] == 0, command
assert 'emma2024805/flux-panel-custom/releases/download/v1.4.3-stable.1/install.sh' in command['data'], command
assert '-a 127.0.0.1:17365' in command['data'], command
PY

docker restart flux-custom-backend >/dev/null
for _ in $(seq 1 60); do
  state="$(docker inspect -f '{{.State.Health.Status}}' flux-custom-backend 2>/dev/null || true)"
  test "$state" = healthy && break
  sleep 2
done

for _ in $(seq 1 30); do
  code="$(curl -sS -o /tmp/flux-smoke-after-restart.json -w '%{http_code}' \
    -X POST http://127.0.0.1:17366/api/v1/config/get \
    -H 'Content-Type: application/json' -d '{"name":"ip"}' || true)"
  test "$code" = 200 && break
  sleep 1
done
test "$code" = 200
grep -Fq '127.0.0.1:17365' /tmp/flux-smoke-after-restart.json

echo RELEASE_SMOKE_TEST_OK
