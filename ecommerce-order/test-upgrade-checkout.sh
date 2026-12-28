#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Stop before test grants and run only in the new temporary container.
program=$(sed '/^cd /d; /^mysql ecommerce_order < /,$d' scripts/test-order-phase1-mysql.sh)
program+=$'\n'
program+=$(cat <<'CHECK'
sed '/^CREATE TABLE checkout_activation/,$d' docs/sql/migrations/2026-12-27-checkout-order.sql | mysql
mysql ecommerce_order -e "insert into checkout_route(order_no,user_id,origin,phase,generation) values('fixture',1,'LEGACY','FAILED','g')"
upgrade(){
    { echo "SET @checkout_ticket='sandbox',@checkout_active=$1;"; cat ecommerce-order/upgrade-checkout-v1.sql; } | mysql
}
if upgrade 0; then echo 'Unexpected inactive marker' >&2; exit 1; fi
mysql ecommerce_order -e 'DROP PROCEDURE upgrade_checkout_first_release'
upgrade 1
test "$(mysql ecommerce_order -Nse 'select activated from checkout_activation')" = 1
test "$(mysql ecommerce_order -Nse 'select ticket from checkout_upgrade_audit')" = sandbox
echo 'Reviewed upgrade passed'
CHECK
)
bash -c "$program"
