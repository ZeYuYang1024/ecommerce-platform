#!/usr/bin/env bash
# Start a local demo and keep the application processes attached to this script.
verify_checkout_schema() {
  local index_columns
  db -Nse 'SELECT client_request_id, checkout_fingerprint, coupon_discount_amount, user_coupon_id
           FROM ecommerce_order.`order` LIMIT 0' || return 1
  index_columns=$(db -Nse "SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX)
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA='ecommerce_order' AND TABLE_NAME='order'
      AND INDEX_NAME='uk_order_checkout' AND NON_UNIQUE=0") || return 1
  if [[ $index_columns != user_id,client_request_id ]]; then
    echo 'Missing unique checkout key (user_id, client_request_id) on ecommerce_order.order.' >&2
    return 1
  fi
}

if [[ ${BASH_SOURCE[0]} != "$0" ]]; then return; fi

set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
root="$PWD"

shop_only=false
skip_java_build=false
verify_shopping=false
for option in "$@"; do
  case "$option" in
    --shop-only) shop_only=true ;;
    --skip-java-build) skip_java_build=true ;;
    --verify-shopping) shop_only=true; verify_shopping=true ;;
    *) echo "Usage: bash scripts/start-demo.sh [--shop-only] [--skip-java-build] [--verify-shopping]" >&2; exit 2 ;;
  esac
done

offset=${DEMO_PORT_OFFSET:-0}
if "$verify_shopping"; then
  offset=${DEMO_PORT_OFFSET:-$((12000 + RANDOM % 20000))}
fi
isolated_middleware=false
middleware_offset=0
if "$verify_shopping" || (( offset != 0 )); then
  isolated_middleware=true
  middleware_offset=$offset
fi
mysql_port=${DEMO_MYSQL_PORT:-$((3306 + middleware_offset))}
redis_port=${DEMO_REDIS_PORT:-$((6379 + middleware_offset))}
nacos_port=${DEMO_NACOS_PORT:-$((8848 + middleware_offset))}
rocket_port=${DEMO_ROCKETMQ_PORT:-$((9876 + middleware_offset))}
minio_port=${DEMO_MINIO_PORT:-$((9000 + middleware_offset))}
search_port=${DEMO_ELASTICSEARCH_PORT:-$((9200 + middleware_offset))}
broker_port=$((10911 + middleware_offset))
web_port=$((3000 + offset))
admin_port=$((5173 + offset))
export DEMO_GATEWAY_URL="http://127.0.0.1:$((8080 + offset))"
export DEMO_ELASTICSEARCH_URL="http://127.0.0.1:$search_port"
export DEV_GATEWAY_URL="$DEMO_GATEWAY_URL"
default_logs="$root/.build-local/demo"
if (( offset != 0 )); then default_logs="$default_logs/$web_port"; fi
logs="${DEMO_LOG_DIR:-$default_logs}"
mkdir -p "$logs"
logs=$(cd "$logs" && pwd)
export DEMO_LOG_DIR="$logs"

middleware=(mysql redis nacos rocketmq-namesrv rocketmq-broker minio)
modules=(auth:8091 user:8081 product:8082 inventory:8083 cart:8086 order:8084 payment:8085
         file:8090 member:8096 recommendation:8099)
if ! "$shop_only"; then
  middleware+=(elasticsearch)
  modules+=(merchant:8087 coupon:8088 notification:8089 search:8092 seckill:8093 monitor:8094)
fi
modules+=(gateway:8080)

ports=("$web_port")
if ! "$shop_only"; then ports+=("$admin_port"); fi
if "$isolated_middleware"; then
  ports+=("$mysql_port" "$redis_port" "$nacos_port" "$((nacos_port + 1000))"
          "$rocket_port" "$broker_port" "$((broker_port - 2))" "$minio_port")
  if ! "$shop_only"; then ports+=("$search_port"); fi
fi
for entry in "${modules[@]}"; do
  port=${entry#*:}
  ports+=("$((port + offset))")
done
python3 - "${ports[@]}" <<'PY'
import socket
import sys

ports = list(map(int, sys.argv[1:]))
if len(ports) != len(set(ports)):
    sys.exit("The demo configuration assigns the same port to multiple services.")
for port in ports:
    with socket.socket() as sock:
        if sock.connect_ex(("127.0.0.1", port)) == 0:
            sys.exit(f"Demo port {port} is already in use. Set DEMO_PORT_OFFSET to use different ports.")
PY

pids=()
compose_started=false
project_binding=
cleanup() {
  if [[ -n ${pids[0]:-} ]]; then
    kill "${pids[@]}" 2>/dev/null || true
    wait "${pids[@]}" 2>/dev/null || true
  fi
  if "$compose_started"; then
    if [[ -n $project_binding && $(cat "$logs/compose-project" 2>/dev/null) == "$project_binding" ]]; then
      rm -f "$logs/compose-project"
    fi
    docker compose logs --no-color >"$logs/middleware.log" 2>&1 || true
    docker compose down --volumes || true
  fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

await_ready() {
  local label=$1
  shift
  local deadline=$((SECONDS + 180))
  until "$@" >/dev/null 2>&1; do
    if (( SECONDS >= deadline )); then
      echo "Timed out waiting for $label. Check Docker logs or $logs." >&2
      return 1
    fi
    sleep 2
  done
}

http() { curl --noproxy '*' -fsS --max-time 5 "$@"; }
db() {
  docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4 "$@"' mysql "$@"
}
broker_ready() {
  docker compose exec -T rocketmq-broker sh mqadmin clusterList -n rocketmq-namesrv:9876 | grep 'DefaultCluster'
}
nacos_ready() {
  http "http://127.0.0.1:$nacos_port/nacos/v3/admin/core/state/readiness" | grep '"data":"ok"'
}
redis_ready() {
  [[ $(docker compose exec -T redis redis-cli --no-auth-warning -a root ping) == PONG ]]
}
gateway_ready() {
  http "$DEMO_GATEWAY_URL/api/v1/products/1" | python3 -c 'import json,sys; r=json.load(sys.stdin); sys.exit(r.get("code") != 200 or not r["data"]["skus"])'
}
gateway_inventory_ready() {
  local token
  token=$(http "$DEMO_GATEWAY_URL/api/v1/auth/login" -H 'Content-Type: application/json' \
    --data '{"username":"testuser","password":"test123"}' | python3 -c '
import json, sys
response = json.load(sys.stdin)
token = response["data"]["token"]
if response["code"] != 200 or not token:
    sys.exit(1)
print(token)
') || return 1
  http "$DEMO_GATEWAY_URL/api/v1/inventory/1" -H "Authorization: Bearer $token" | python3 -c '
import json, sys
response = json.load(sys.stdin)
sys.exit(response.get("code") != 200 or not isinstance(response["data"].get("availableStock"), int))
'
}
start_app() {
  local name=$1
  local directory=$2
  shift 2
  (cd "$directory"; exec "$@") >"$logs/$name.log" 2>&1 &
  pids+=("$!")
}

if "$isolated_middleware"; then
  compose_dir=$(mktemp -d "$logs/compose.XXXXXXXX")
  project_id=$(printf '%s' "${compose_dir##*.}" | tr '[:upper:]' '[:lower:]')
  export COMPOSE_PROJECT_NAME="ecommerce-demo-$project_id"
  export COMPOSE_FILE="$root/docker-compose.yml:$compose_dir/compose.yml"
  cat > "$compose_dir/compose.yml" <<YAML
services:
  mysql:
    container_name: !reset null
    ports: !override ["127.0.0.1:$mysql_port:3306"]
  redis:
    container_name: !reset null
    ports: !override ["127.0.0.1:$redis_port:6379"]
  nacos:
    container_name: !reset null
    ports: !override ["127.0.0.1:$nacos_port:8848", "127.0.0.1:$((nacos_port + 1000)):9848"]
  rocketmq-namesrv:
    container_name: !reset null
    ports: !override ["127.0.0.1:$rocket_port:9876"]
  rocketmq-broker:
    container_name: !reset null
    ports: !override ["127.0.0.1:$broker_port:$broker_port", "127.0.0.1:$((broker_port - 2)):$((broker_port - 2))"]
    command:
      - sh
      - -ec
      - |
        cat /home/rocketmq/conf/broker.conf > /tmp/demo-broker.conf
        echo "listenPort=$broker_port" >> /tmp/demo-broker.conf
        exec sh mqbroker -n rocketmq-namesrv:9876 -c /tmp/demo-broker.conf
  minio:
    container_name: !reset null
    ports: !override ["127.0.0.1:$minio_port:9000"]
  elasticsearch:
    container_name: !reset null
    ports: !override ["127.0.0.1:$search_port:9200"]
YAML
  compose_started=true
fi

docker compose up -d "${middleware[@]}"
if [[ $(docker compose port mysql 3306) != "127.0.0.1:$mysql_port" ]]; then
  echo "MySQL in this Compose project is not published at 127.0.0.1:$mysql_port." >&2
  exit 1
fi
await_ready MySQL db -Nse 'SELECT 1'
await_ready Redis redis_ready
await_ready Nacos nacos_ready
await_ready RocketMQ broker_ready
await_ready MinIO http "http://127.0.0.1:$minio_port/minio/health/live"
if ! "$shop_only"; then
  await_ready Elasticsearch http "$DEMO_ELASTICSEARCH_URL/_cluster/health"
fi

migrations=docs/sql/migrations
db < docs/init.sql
db < "$migrations/2026-11-29-admin-rbac-route-permissions.sql"
db < ecommerce-recommendation/sql/init.sql
db < "$migrations/2026-05-17-merchant-marketing-tenant-columns.sql"
db ecommerce_inventory < "$migrations/2026-05-28-inventory-event-log.sql"
db < "$migrations/2026-06-01-member-init.sql"
db < "$migrations/2026-06-02-member-phase2a-init.sql"
db < "$migrations/2026-06-02-order-points-reservation.sql"
db < "$migrations/2026-11-28-buyer-after-sale.sql"
db < "$migrations/2026-11-28-commerce-consistency.sql"
db < "$migrations/2026-11-28-checkout-operations.sql"
db < "$migrations/2026-11-29-order-coupon-checkout.sql"
db < "$migrations/2026-11-28-fulfillment-refund-integrity.sql"
db < "$migrations/2026-11-29-seckill-stock-release.sql"
verify_checkout_schema
outbox_schemas=(ecommerce_product ecommerce_inventory ecommerce_order ecommerce_payment)
if ! "$shop_only"; then outbox_schemas+=(ecommerce_merchant); fi
for schema in "${outbox_schemas[@]}"; do
  db "$schema" < "$migrations/2026-05-28-transactional-outbox.sql"
  db "$schema" -Nse 'SELECT status, next_retry_at FROM message_outbox LIMIT 0'
done
if [[ $(db -Nse "SELECT COUNT(*) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='ecommerce_payment' AND TABLE_NAME='payment' AND INDEX_NAME='uk_payment_order_no'") == 0 ]]; then
  db ecommerce_payment < "$migrations/2026-05-29-payment-order-unique.sql"
fi

python3 docker/rocketmq/provision-merchant-topics.py \
  --nameserver rocketmq-namesrv:9876 --cluster DefaultCluster --queues 4 -- \
  docker compose exec -T rocketmq-broker

for topic in order-created order-cancelled order-paid order-refunded order-stock-reserved order-stock-consumed order-refund-required after-sale-refund-requested after-sale-stock-release product-created review-created seckill-order seckill-stock-release outbound-shipped shipping-dispatched shipping-exception order-delivered warehouse-stock-changed recommendation-signal; do
  result=$(docker compose exec -T rocketmq-broker sh mqadmin updateTopic     -n rocketmq-namesrv:9876 -c DefaultCluster -t "$topic" -r 4 -w 4 2>&1)
  if [[ $result != *success* ]]; then printf '%s\n' "$result" >&2; exit 1; fi
done

if ! "$skip_java_build"; then mvn -B -ntp -Dmaven.test.skip=true package; fi
for entry in "${modules[@]}"; do
  module=${entry%:*}
  port=${entry#*:}
  name="ecommerce-$module"
  jar="$root/$name/target/$name-1.0-SNAPSHOT.jar"
  if [[ ! -f "$jar" ]]; then echo "Missing $jar" >&2; exit 1; fi
  args=(--server.address=127.0.0.1 "--server.port=$((port + offset))"
        --spring.cloud.nacos.discovery.ip=127.0.0.1
        "--spring.cloud.nacos.discovery.server-addr=127.0.0.1:$nacos_port"
        --spring.boot.admin.client.enabled=false
        --spring.data.redis.host=127.0.0.1 "--spring.data.redis.port=$redis_port"
        --spring.data.redis.password=root "--rocketmq.name-server=127.0.0.1:$rocket_port")
  # Only modules with a datasource receive the matching local database URL.
  case "$module" in
    gateway|cart|file|search|monitor) ;;
    recommendation)
      args+=("--spring.datasource.url=jdbc:mysql://127.0.0.1:$mysql_port/ecommerce_recommendation?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true") ;;
    *) args+=("--spring.datasource.url=jdbc:mysql://127.0.0.1:$mysql_port/ecommerce_$module?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai") ;;
  esac
  if [[ $module == file ]]; then args+=("--minio.endpoint=http://127.0.0.1:$minio_port"); fi
  if [[ $module == search ]]; then args+=("--elasticsearch.host=127.0.0.1" "--elasticsearch.port=$search_port"); fi
  start_app "$name" "$root/$name" java -XX:ActiveProcessorCount=2 -Xms64m -Xmx256m -jar "$jar" "${args[@]}"
done

for entry in "${modules[@]}"; do
  port=${entry#*:}
  await_ready "ecommerce-${entry%:*}" http "http://127.0.0.1:$((port + offset))/actuator/health"
done
await_ready 'gateway product route' gateway_ready
await_ready 'gateway inventory route' gateway_inventory_ready
python3 scripts/seed-demo-product-images.py

npm --prefix ecommerce-web ci
start_app storefront "$root/ecommerce-web" ./node_modules/.bin/nuxt dev --host 127.0.0.1 --port "$web_port"
await_ready storefront http "http://127.0.0.1:$web_port"
printf 'Storefront %s (testuser / test123)\n' "http://127.0.0.1:$web_port"

if ! "$shop_only"; then
  npm --prefix ecommerce-admin ci
  start_app admin "$root/ecommerce-admin" ./node_modules/.bin/vite --host 127.0.0.1 --port "$admin_port" --strictPort
  await_ready admin http "http://127.0.0.1:$admin_port"
  printf 'Admin %s (admin / admin123)\n' "http://127.0.0.1:$admin_port"
fi
if "$isolated_middleware"; then
  # Standalone Playwright runs use this project for SQL against the matching storefront.
  project_binding="$web_port $COMPOSE_PROJECT_NAME"
  printf '%s\n' "$project_binding" > "$logs/compose-project"
fi
printf 'Demo ready. Logs: %s\n' "$logs"
if "$verify_shopping"; then
  export PLAYWRIGHT_BASE_URL="http://127.0.0.1:$web_port"
  export PLAYWRIGHT_INVENTORY_URL="http://127.0.0.1:$((8083 + offset))"
  export PLAYWRIGHT_VERIFY_OUTBOX=1
  cd "$root/ecommerce-web"
  if [[ -z ${PLAYWRIGHT_BROWSER_CHANNEL:-} ]]; then
    if [[ ${CI:-} == true ]]; then
      ./node_modules/.bin/playwright install --with-deps chromium
    elif command -v google-chrome >/dev/null; then
      export PLAYWRIGHT_BROWSER_CHANNEL=chrome
    else
      ./node_modules/.bin/playwright install chromium
    fi
  fi
  ./node_modules/.bin/playwright test --workers=1 \
    tests/e2e/full-shopping-flow-real.spec.ts tests/checkout-integrity.spec.ts
  exit
fi

# Wait for application failures on both macOS Bash and newer Bash releases.
while true; do
  for pid in "${pids[@]}"; do
    if ! kill -0 "$pid" 2>/dev/null; then
      echo "A demo process stopped. Check $logs." >&2
      exit 1
    fi
  done
  sleep 2
done
