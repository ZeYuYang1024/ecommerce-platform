#!/usr/bin/env bash
# Disposable Merchant database and real RocketMQ, restricted to random loopback ports.
set -euo pipefail

repo=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
cd -- "$repo"
if [[ ${1:-} != -- || $# -lt 2 ]]; then
  echo 'Usage: scripts/test-merchant-outbox-pilot.sh -- <command> [args...]' >&2
  exit 2
fi
shift

token=$(openssl rand -hex 24)
password=$(openssl rand -hex 16)
prefix="merchant-outbox-pilot-${token:0:12}"
network="$prefix-net"
db="$prefix-mysql"
namesrv="$prefix-namesrv"
broker="$prefix-broker"
tmp=$(mktemp -d)
cleanup() {
  docker unpause "$broker" >/dev/null 2>&1 || true
  docker rm -f "$broker" "$namesrv" "$db" >/dev/null 2>&1 || true
  docker network rm "$network" >/dev/null 2>&1 || true
  rm -f "$tmp/broker.conf"
  rmdir "$tmp"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

wait_for() {
  local deadline=$((SECONDS + 90))
  until "$@" >/dev/null 2>&1; do
    if (( SECONDS >= deadline )); then
      echo "Timed out waiting for $1" >&2
      docker logs --tail 40 "$broker" >&2 || true
      docker logs --tail 25 "$namesrv" >&2 || true
      exit 1
    fi
    sleep 1
  done
}

loopback_port() {
  python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])'
}

docker network create "$network" >/dev/null
docker run --rm -d --name "$db" --network "$network" -p "127.0.0.1:$(loopback_port):3306" \
  --tmpfs /var/lib/mysql:rw,size=1g -e MYSQL_ROOT_PASSWORD="$password" mysql:26.10.0.1 >/dev/null
mysql() {
  docker exec -i "$db" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --default-character-set=utf8mb4 -uroot "$@"' sh "$@"
}
mysql_ready() {
  mysql --protocol=TCP -h127.0.0.1 -Nse 'SELECT 1'
}
wait_for mysql_ready
mysql -Nse "SELECT CONCAT('MERCHANT_PILOT_MYSQL ', VERSION(), ' timezone=', @@session.time_zone)"
mysql < docs/init.sql
mysql ecommerce_merchant < docs/sql/migrations/2026-05-28-transactional-outbox.sql
mysql < docs/sql/migrations/2026-12-27-merchant-approval-notification.sql
if [[ ${MERCHANT_PILOT_LISTENERS:-0} == 1 ]]; then
  mysql < docs/sql/migrations/2026-05-17-merchant-marketing-tenant-columns.sql
  mysql ecommerce_product < docs/sql/migrations/2026-05-28-transactional-outbox.sql
fi
mysql <<SQL
CREATE DATABASE merchant_pilot_guard;
CREATE TABLE merchant_pilot_guard.guard (token VARCHAR(48) PRIMARY KEY);
INSERT INTO merchant_pilot_guard.guard VALUES ('$token');
CREATE PROCEDURE merchant_pilot_guard.match_innodb_wait(IN requester_id BIGINT, IN blocker_id BIGINT)
SQL SECURITY DEFINER READS SQL DATA
SELECT EXISTS (
  SELECT 1
  FROM performance_schema.data_lock_waits waits
  JOIN performance_schema.threads requester
    ON requester.THREAD_ID = waits.REQUESTING_THREAD_ID
  JOIN information_schema.innodb_trx blocker
    ON blocker.trx_id = waits.BLOCKING_ENGINE_TRANSACTION_ID
  WHERE waits.ENGINE = 'INNODB'
    AND requester.PROCESSLIST_ID = requester_id
    AND blocker.trx_mysql_thread_id = blocker_id
);
CREATE USER 'merchant_pilot'@'%' IDENTIFIED BY '$password';
GRANT SELECT, UPDATE, INSERT, DELETE ON ecommerce_merchant.* TO 'merchant_pilot'@'%';
GRANT SELECT, UPDATE, INSERT, DELETE ON ecommerce_notification.* TO 'merchant_pilot'@'%';
GRANT SELECT ON merchant_pilot_guard.guard TO 'merchant_pilot'@'%';
GRANT EXECUTE ON PROCEDURE merchant_pilot_guard.match_innodb_wait TO 'merchant_pilot'@'%';
SQL

if [[ ${MERCHANT_PILOT_LISTENERS:-0} == 1 ]]; then
  mysql <<'SQL'
GRANT SELECT, INSERT, UPDATE, DELETE ON ecommerce_auth.* TO 'merchant_pilot'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON ecommerce_product.* TO 'merchant_pilot'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON ecommerce_seckill.* TO 'merchant_pilot'@'%';
SQL
fi

image=ecommerce-local/rocketmq:5.5.1
docker image inspect "$image" --format 'MERCHANT_PILOT_ROCKETMQ_IMAGE {{.Id}}' ||
  { echo "Build the repository's pinned RocketMQ image with docker compose build rocketmq-broker" >&2; exit 1; }
docker run --rm -d --name "$namesrv" --network "$network" --network-alias namesrv \
  -p "127.0.0.1:$(loopback_port):9876" --tmpfs /home/rocketmq/logs:rw,uid=3000,gid=3000 \
  -e 'JAVA_OPT_EXT=-Xms128m -Xmx256m -Xmn64m -XX:ActiveProcessorCount=2' "$image" sh mqnamesrv >/dev/null
broker_port=$(loopback_port)
cat >"$tmp/broker.conf" <<CONFIG
brokerClusterName=MerchantPilot
brokerName=merchant-pilot
brokerId=0
brokerIP1=127.0.0.1
listenPort=$broker_port
autoCreateTopicEnable=false
autoCreateSubscriptionGroup=true
storePathRootDir=/home/rocketmq/store
storePathCommitLog=/home/rocketmq/store/commitlog
CONFIG
if [[ ${MERCHANT_PILOT_LISTENERS:-0} == 1 ]]; then
  # Broker retry delay levels for disposable strict-mode and transient fault tests.
  printf '%s\n' 'messageDelayLevel=1s 1s 1s 1s 1s 1s 1s 1s 1s 1s 1s 1s 1s 1s 1s 1s 1s 1s' >>"$tmp/broker.conf"
fi
chmod 644 "$tmp/broker.conf"
docker run --rm -d --name "$broker" --label "ecommerce.merchant-pilot=$token" --network "$network" \
  -p "127.0.0.1:$broker_port:$broker_port" \
  --tmpfs /home/rocketmq/store:rw,size=512m,uid=3000,gid=3000 \
  --tmpfs /home/rocketmq/logs:rw,size=256m,uid=3000,gid=3000 \
  -e 'JAVA_OPT_EXT=-Xms192m -Xmx384m -Xmn96m -XX:ActiveProcessorCount=2' \
  -v "$tmp/broker.conf:/tmp/merchant-pilot.conf:ro" "$image" \
  sh mqbroker -n namesrv:9876 -c /tmp/merchant-pilot.conf >/dev/null
mqadmin() {
  timeout 12s docker exec "$broker" sh mqadmin "$@"
}
broker_ready() {
  mqadmin clusterList -n namesrv:9876 | grep -F 'merchant-pilot'
}
wait_for broker_ready
broker_ready
if [[ ${MERCHANT_PILOT_DEFER_TOPICS:-0} != 1 ]]; then
  python3 docker/rocketmq/provision-merchant-topics.py \
    --nameserver namesrv:9876 --cluster MerchantPilot --queues 1 -- docker exec "$broker"
fi

export MERCHANT_PILOT_MYSQL_URL="jdbc:mysql://127.0.0.1:$(docker port "$db" 3306/tcp | cut -d: -f2)/ecommerce_merchant?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
export NOTIFICATION_PILOT_MYSQL_URL="${MERCHANT_PILOT_MYSQL_URL/ecommerce_merchant/ecommerce_notification}"
if [[ ${MERCHANT_PILOT_LISTENERS:-0} == 1 ]]; then
  export AUTH_PILOT_MYSQL_URL="${MERCHANT_PILOT_MYSQL_URL/ecommerce_merchant/ecommerce_auth}"
  export PRODUCT_PILOT_MYSQL_URL="${MERCHANT_PILOT_MYSQL_URL/ecommerce_merchant/ecommerce_product}"
  export SECKILL_PILOT_MYSQL_URL="${MERCHANT_PILOT_MYSQL_URL/ecommerce_merchant/ecommerce_seckill}"
fi
export MERCHANT_PILOT_MYSQL_PASSWORD="$password" MERCHANT_PILOT_TOKEN="$token" MERCHANT_PILOT_BROKER="$broker"
export MERCHANT_PILOT_NAMESRV="127.0.0.1:$(docker port "$namesrv" 9876/tcp | cut -d: -f2)"
"$@"
