#!/usr/bin/env bash
# Real producer and four listener containers in an isolated MySQL and Broker round.
set -euo pipefail
repo=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
cd -- "$repo"

if [[ ${1:-} != --inside ]]; then
  if [[ $# != 0 ]]; then echo "Usage: scripts/test-merchant-pilot-listeners.sh" >&2; exit 2; fi
  exec env MERCHANT_PILOT_LISTENERS=1 scripts/test-merchant-outbox-pilot.sh -- bash \
    "$repo/scripts/test-merchant-pilot-listeners.sh" --inside
fi

guard=${MERCHANT_PILOT_TOKEN:?missing fixture guard}
broker=${MERCHANT_PILOT_BROKER:?missing fixture Broker}
[[ $guard =~ ^[a-f0-9]{48}$ && $broker == "merchant-outbox-pilot-${guard:0:12}-broker" ]]
[[ $(docker inspect -f '{{index .Config.Labels "ecommerce.merchant-pilot"}}' "$broker") == "$guard" ]]
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
export MERCHANT_LISTENER_MANIFEST="$scratch/merchant-wire.properties"
export MERCHANT_LISTENER_LEGACY_WIRE="$repo/ecommerce-merchant/src/test/resources/merchant-outbox-golden/merchant-approved.json"

# Upstream reactor modules have no matching test. Enforce a new passing XML result
# for the exact target that each Maven command is supposed to execute.
run_it() {
  local module=$1 class=$2 fqcn=$3 started report
  started=$(date +%s%N)
  mvn -B -ntp -pl "ecommerce-$module" -am "-Dtest=$class" -Dsurefire.failIfNoSpecifiedTests=false test
  report="ecommerce-$module/target/surefire-reports/TEST-$fqcn.xml"
  python3 - "$report" "$started" <<'PY'
import pathlib
import sys
import xml.etree.ElementTree as ET

report, started = pathlib.Path(sys.argv[1]), int(sys.argv[2])
if report.stat().st_mtime_ns < started:
    raise SystemExit(f"Stale target report: {report}")
result = ET.parse(report).getroot()
actual = {key: int(result.attrib[key]) for key in ("tests", "failures", "errors", "skipped")}
if actual != {"tests": 1, "failures": 0, "errors": 0, "skipped": 0}:
    raise SystemExit(f"Unexpected target report for {report}: {actual}")
print(f"PILOT_TARGET_SUITE {result.attrib['name']} {actual}")
PY
}

run_it merchant MerchantListenerSourceIT com.ecommerce.merchant.outbox.MerchantListenerSourceIT
test -s "$MERCHANT_LISTENER_MANIFEST"
run_it auth MerchantApprovedListenerIT com.ecommerce.auth.consumer.MerchantApprovedListenerIT
run_it product MerchantClosedListenerIT com.ecommerce.product.consumer.MerchantClosedListenerIT
run_it seckill MerchantClosedListenerIT com.ecommerce.seckill.consumer.MerchantClosedListenerIT
run_it notification MerchantApprovalListenerIT com.ecommerce.notification.service.impl.MerchantApprovalListenerIT
