#!/usr/bin/env bash
# Exercise the same provisioner used by the local startup scripts.
set -euo pipefail
repo=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
cd -- "$repo"

if [[ ${1:-} != --inside ]]; then
  exec env MERCHANT_PILOT_DEFER_TOPICS=1     scripts/test-merchant-outbox-pilot.sh -- bash "$repo/scripts/test-merchant-topic-provisioning.sh" --inside
fi

broker=${MERCHANT_PILOT_BROKER:?use the disposable Merchant pilot fixture}
guard=${MERCHANT_PILOT_TOKEN:?missing fixture guard}
[[ $broker == "merchant-outbox-pilot-${guard:0:12}-broker" ]]
[[ $(docker inspect -f '{{index .Config.Labels "ecommerce.merchant-pilot"}}' "$broker") == "$guard" ]]
evidence=$(mktemp -d)
trap 'rm -rf -- "$evidence"' EXIT

admin() { timeout 12s docker exec "$broker" sh mqadmin "$@"; }
provision() {
  python3 docker/rocketmq/provision-merchant-topics.py --cluster MerchantPilot "$@"
}
expect_failure() {
  local diagnostic=$1
  shift
  if "$@" >"$evidence/failure" 2>&1; then
    echo "Expected provisioning failure: $diagnostic" >&2
    exit 1
  fi
  cat "$evidence/failure"
  grep -Fq "$diagnostic" "$evidence/failure"
}

for topic in merchant-approved merchant-closed; do
  admin topicRoute -n namesrv:9876 -t "$topic" 2>&1 |
    grep -F "CODE: 17  DESC: No topic route info in name server for the topic: $topic"
done

# The shim delays the first successful route lookup after the real updateTopic.
# All other operations talk to the running 5.5.1 Broker / NameServer.
export TEST_MERCHANT_TOPIC_STATE="$evidence/created"
cat >"$evidence/delay-route" <<'SH'
#!/usr/bin/env bash
set -euo pipefail
broker=$1
shift
if [[ $2 != mqadmin ]]; then exec docker exec "$broker" "$@"; fi
shift 2
if [[ $1 == updateTopic && $7 == merchant-approved ]]; then
  docker exec "$broker" sh mqadmin "$@"
  touch "$TEST_MERCHANT_TOPIC_STATE"
elif [[ $1 == topicRoute && $5 == merchant-approved && -f $TEST_MERCHANT_TOPIC_STATE ]]; then
  rm "$TEST_MERCHANT_TOPIC_STATE"
  echo "CODE: 17  DESC: No topic route info in name server for the topic: $5" >&2
  echo "MERCHANT_TOPIC_DELAY injected one stale NameServer read" >>"${TEST_MERCHANT_TOPIC_STATE}.evidence"
else
  exec docker exec "$broker" sh mqadmin "$@"
fi
SH

provision --nameserver namesrv:9876 --queues 1 -- bash "$evidence/delay-route" "$broker" |
  tee "$evidence/first"
[[ $(grep -c '^MERCHANT_TOPIC_CREATED' "$evidence/first") == 2 ]]
cat "${TEST_MERCHANT_TOPIC_STATE}.evidence"
cat >"$evidence/read-only" <<'SH'
#!/usr/bin/env bash
set -euo pipefail
broker=$1
shift
if [[ $1 == sh && $2 == mqadmin && $3 == updateTopic ]]; then
  echo 'Second provisioning run must not update the Broker' >&2
  exit 42
fi
exec docker exec "$broker" "$@"
SH
provision --nameserver namesrv:9876 --queues 1 -- bash "$evidence/read-only" "$broker" |
  tee "$evidence/second"
! grep -q '^MERCHANT_TOPIC_CREATED' "$evidence/second"
diff <(grep '^MERCHANT_TOPIC ' "$evidence/first") "$evidence/second"

expect_failure 'route drift' provision --nameserver namesrv:9876 --queues 2 -- docker exec "$broker"
expect_failure 'cannot query cluster' provision --nameserver 127.0.0.1:1 --queues 1 -- docker exec "$broker"
expect_failure 'clusterList exited' provision --nameserver namesrv:9876 --queues 1 -- docker exec "$broker" command-that-does-not-exist
provision --nameserver namesrv:9876 --queues 1 -- docker exec "$broker" >"$evidence/after"
diff "$evidence/second" "$evidence/after"

cat >"$evidence/bad-route" <<'SH'
#!/usr/bin/env bash
set -euo pipefail
mode=$1 broker=$2
shift 2
if [[ $2 != mqadmin ]]; then exec docker exec "$broker" "$@"; fi
shift 2
if [[ $1 == topicRoute && $5 == merchant-approved ]]; then
  case "$mode" in
    acl)
      echo 'CODE: 16 DESC: No permission for this request' >&2
      ;;
    stale)
      echo "CODE: 17  DESC: No topic route info in name server for the topic: $5" >&2
      ;;
    null)
      echo 'null'
      ;;
    partial)
      docker exec "$broker" sh mqadmin "$@" | sed 's/"brokerName":"merchant-pilot"/"brokerName":"different-broker"/'
      ;;
  esac
elif [[ $1 == updateTopic ]]; then
  echo 'Unexpected update during a negative route test' >&2
  exit 42
else
  exec docker exec "$broker" sh mqadmin "$@"
fi
SH
expect_failure 'No permission' provision --nameserver namesrv:9876 --queues 1 -- bash "$evidence/bad-route" acl "$broker"
expect_failure 'route drift' provision --nameserver namesrv:9876 --queues 1 -- bash "$evidence/bad-route" partial "$broker"
expect_failure 'which exists on' provision --nameserver namesrv:9876 --queues 1 -- bash "$evidence/bad-route" stale "$broker"
expect_failure 'expected an object' provision --nameserver namesrv:9876 --queues 1 -- bash "$evidence/bad-route" null "$broker"

mvn -B -ntp -pl ecommerce-merchant -am -Dtest=MerchantOutboxBaselineIT#oldPublisherEmitsTheStoredMerchantAuditContractsToARealBroker   -Dsurefire.failIfNoSpecifiedTests=false test
