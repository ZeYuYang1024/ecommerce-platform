#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Reuse the guarded sandbox and insert the order migration before grants.
program=$(sed "/^cd /d" scripts/test-order-phase1-mysql.sh |
 sed '/^mysql ecommerce_order < /a mysql < docs/sql/migrations/2026-12-27-checkout-order.sql\nexport ORDER_CHECKOUT_TEST=1')
bash -c "$program" sandbox -- mvn -o -B -ntp -pl ecommerce-order -am test "$@"
