#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
id=$(docker run --rm -d -p 127.0.0.1::3306 -e MYSQL_ALLOW_EMPTY_PASSWORD=yes --tmpfs /var/lib/mysql mysql:8.4)
trap 'docker stop "$id" >/dev/null' EXIT
export MEMBER_DOCKER_PORT=$(docker port "$id" 3306/tcp | cut -d: -f2)
for i in {1..60}; do
  docker exec "$id" mysql -h127.0.0.1 -e 'SELECT VERSION(),@@transaction_isolation' 2>/dev/null && break
  sleep 1
done
(
  cat docs/sql/migrations/2026-06-*member*
  sed -n '35,38p' docs/sql/migrations/*commerce-consistency*
  sed -n '45,52p' docs/sql/migrations/*fulfillment-refund*
  cat docs/sql/migrations/2026-12-27-checkout-member.sql
) | docker exec -i "$id" mysql
mvn -o -pl ecommerce-member -am test
