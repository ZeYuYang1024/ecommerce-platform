#!/usr/bin/env bash
# Compile the reviewed legacy snapshot in a disposable directory and keep its classes isolated.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
tmp=$(mktemp -d)
cleanup() { rm -rf -- "$tmp"; }
trap cleanup EXIT
mkdir "$tmp/checkout"
git archive 89976b565935478cdefb5b0d50f8a678dd94029f | tar -x -C "$tmp/checkout"
(
  cd "$tmp/checkout"
  mvn -B -ntp -pl ecommerce-auth,ecommerce-notification -am -Dmaven.test.skip=true package
)
for module in common auth notification; do
  mv "$tmp/checkout/ecommerce-$module/target/classes" "$tmp/old-$module"
done
export MERCHANT_APPROVAL_LEGACY_ROOT="$tmp"
mvn -B -ntp -pl ecommerce-merchant -am -Dtest=MerchantApprovalCompatibilityIT -Dsurefire.failIfNoSpecifiedTests=false test
