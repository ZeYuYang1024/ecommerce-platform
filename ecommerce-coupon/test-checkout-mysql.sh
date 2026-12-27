#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export COUPON_SANDBOX_PASSWORD=$(openssl rand -hex 20)
export COUPON_SANDBOX_TOKEN=$(openssl rand -hex 24)
container=$(docker run -d --rm --tmpfs /var/lib/mysql:rw,size=1g -p 127.0.0.1::3306 \
  -e MYSQL_ROOT_PASSWORD="$(openssl rand -hex 20)" mysql:26.10.0.1 --skip-log-bin)
trap 'docker rm -f "$container" >/dev/null' EXIT
sandbox_mysql() {
  docker exec -i "$container" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --protocol=TCP -h127.0.0.1 -uroot --default-character-set=utf8mb4'
}
for i in {1..60}; do
  if sandbox_mysql <<< 'SELECT 1' >/dev/null 2>&1; then break; fi
  sleep 1
done
sandbox_mysql < docs/init.sql
sandbox_mysql < docs/sql/migrations/2026-05-17-merchant-marketing-tenant-columns.sql >/dev/null
sandbox_mysql <<SQL
USE ecommerce_coupon;
CREATE TABLE sandbox_guard(token CHAR(48) PRIMARY KEY);
INSERT INTO sandbox_guard VALUES ('$COUPON_SANDBOX_TOKEN');
INSERT INTO coupon_template(id,name,type,discount_amount) VALUES(1,'sandbox','FLAT',1);
INSERT INTO user_coupon(id,user_id,template_id) VALUES(901,701,1);
CREATE USER 'coupon_it'@'%' IDENTIFIED BY '$COUPON_SANDBOX_PASSWORD';
GRANT SELECT,INSERT,UPDATE,DELETE,TRIGGER ON ecommerce_coupon.* TO 'coupon_it'@'%';
SQL
for i in 1 2; do
  sandbox_mysql < docs/sql/migrations/2026-12-27-checkout-coupon.sql
done
sandbox_mysql <<< 'USE ecommerce_coupon; SELECT VERSION(),@@transaction_isolation,@@time_zone; SHOW CREATE TABLE checkout_branch; SHOW CREATE TABLE user_coupon;'
export COUPON_SANDBOX_PORT=$(docker port "$container" 3306/tcp | cut -d: -f2)
mvn -o -pl ecommerce-coupon -am test "$@"
