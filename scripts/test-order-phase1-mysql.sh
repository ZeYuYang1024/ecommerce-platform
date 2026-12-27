#!/usr/bin/env bash
# Run the order contract suite (or a supplied command) in a disposable MySQL instance.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
container=
cleanup() {
  if [[ -n "$container" ]]; then
    docker stop "$container" >/dev/null
  fi
}
trap cleanup EXIT

password=$(openssl rand -hex 16)
token=$(openssl rand -hex 24)
container=$(docker run --rm -d -p 127.0.0.1::3306 --tmpfs /var/lib/mysql:rw,size=1g \
  -e MYSQL_ROOT_PASSWORD="$password" mysql:26.10.0.1)

mysql() {
  docker exec -i "$container" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --default-character-set=utf8mb4 -uroot "$@"' sh "$@"
}

for ((attempt=0; attempt<60; attempt++)); do
  if docker exec "$container" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=TCP -h127.0.0.1 -uroot -Nse "SELECT 1"' >/dev/null 2>&1; then
    break
  fi
  sleep 1
done
mysql -Nse 'SELECT VERSION()'
mysql < docs/init.sql
for migration in 2026-06-01-member-init 2026-06-02-member-phase2a-init 2026-06-02-order-points-reservation \
  2026-11-28-buyer-after-sale 2026-11-28-commerce-consistency 2026-11-28-checkout-operations \
  2026-11-29-order-coupon-checkout 2026-11-28-fulfillment-refund-integrity 2026-11-29-seckill-stock-release; do
  mysql < "docs/sql/migrations/$migration.sql" >/dev/null
done
mysql ecommerce_order < docs/sql/migrations/2026-05-28-transactional-outbox.sql
mysql -e 'CREATE DATABASE outbox_phase1_test'
mysql outbox_phase1_test < docs/sql/migrations/2026-05-28-transactional-outbox.sql
mysql <<SQL
CREATE DATABASE order_phase1_sandbox;
CREATE TABLE order_phase1_sandbox.guard (token CHAR(48) PRIMARY KEY);
INSERT INTO order_phase1_sandbox.guard VALUES ('$token');
-- For a materialized implicit index lock, MySQL can report the requesting thread
-- in both thread columns. Resolve the blocking connection through its InnoDB transaction.
-- The observer can only ask whether two supplied connections have a matching wait.
CREATE PROCEDURE order_phase1_sandbox.match_innodb_wait(IN requester_id BIGINT, IN blocker_id BIGINT)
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
CREATE USER 'phase1_test'@'%' IDENTIFIED BY '$password';
CREATE USER 'phase0_asset'@'%' IDENTIFIED BY '$password';
GRANT SELECT, INSERT, UPDATE, DELETE ON ecommerce_member.points_reservation TO 'phase0_asset'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON ecommerce_coupon.user_coupon TO 'phase0_asset'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON ecommerce_order.* TO 'phase1_test'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON outbox_phase1_test.* TO 'phase1_test'@'%';
GRANT SELECT ON order_phase1_sandbox.guard TO 'phase1_test'@'%';
GRANT SELECT ON performance_schema.data_lock_waits TO 'phase1_test'@'%';
GRANT EXECUTE ON PROCEDURE order_phase1_sandbox.match_innodb_wait TO 'phase1_test'@'%';
SQL
ORDER_PHASE1_MYSQL_PORT=$(docker port "$container" 3306/tcp | cut -d: -f2)
export ORDER_PHASE1_MYSQL_PORT
export ORDER_PHASE1_MYSQL_USER=phase1_test ORDER_PHASE1_MYSQL_PASSWORD="$password" ORDER_PHASE1_MYSQL_TOKEN="$token"
export OUTBOX_PHASE1_MYSQL_URL="jdbc:mysql://127.0.0.1:${ORDER_PHASE1_MYSQL_PORT}/outbox_phase1_test"
export OUTBOX_PHASE1_MYSQL_USER="$ORDER_PHASE1_MYSQL_USER" OUTBOX_PHASE1_MYSQL_PASSWORD="$password"

if [[ ${1:-} == "--" ]]; then
  shift
  "$@"
else
  mvn -B -ntp -pl ecommerce-order -am test
fi
