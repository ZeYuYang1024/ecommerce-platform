#!/usr/bin/env python3
"""Verify or create the two Merchant topics with RocketMQ 5.5.1 mqadmin."""

import argparse
import json
import re
import subprocess
import sys
import time

TOPICS = ("merchant-approved", "merchant-closed")
READ_WRITE = 6


class ProvisionError(Exception):
    pass


class Provisioner:
    def __init__(self, args):
        self.args = args

    def exec_on_broker(self, operation, *command):
        result = subprocess.run(
            [*self.args.broker_exec, *command],
            capture_output=True, text=True, timeout=12, check=False,
        )
        if result.returncode:
            raise ProvisionError(f"{operation} exited {result.returncode}: {result.stderr.strip()}")
        return result.stdout.strip(), result.stderr.strip()

    def admin(self, command, *options):
        return self.exec_on_broker(command, "sh", "mqadmin", command, "-n", self.args.nameserver, *options)

    def require_absent_from_masters(self, topic, brokers):
        # An absent NameServer route can also be a stale view of existing Broker metadata.
        for addresses in brokers.values():
            master = addresses["0"]
            output, errors = self.exec_on_broker(
                "exportMetadata", "sh", "-ec",
                """dir=$(mktemp -d)
trap 'rm -rf -- "$dir"' EXIT
sh mqadmin exportMetadata -n "$1" -b "$2" -f "$dir" -t >"$dir/admin.log"
test -s "$dir/topic.json"
cat "$dir/topic.json"
""",
                "sh", self.args.nameserver, master,
            )
            if errors:
                raise ProvisionError(f"cannot read topic metadata from {master}: {errors}")
            try:
                topics = json.loads(output)["topicConfigTable"]
                if not isinstance(topics, dict):
                    raise TypeError("topicConfigTable is not an object")
            except (ValueError, KeyError, TypeError) as exc:
                raise ProvisionError(f"invalid topic metadata from {master}") from exc
            if topic in topics:
                raise ProvisionError(f"missing NameServer route for {topic}, which exists on {master}")

    def brokers(self):
        output, errors = self.admin("clusterList")
        if errors or not output.startswith("#Cluster"):
            raise ProvisionError(f"cannot query cluster {self.args.cluster}: {errors or output}")
        brokers = {}
        for row in output.splitlines()[1:]:
            fields = row.split()
            if fields and fields[0] == self.args.cluster:
                if len(fields) < 4 or not fields[2].isdigit():
                    raise ProvisionError("unexpected clusterList broker row")
                _, name, broker_id, address, *_ = fields
                brokers.setdefault(name, {})[broker_id] = address
        if not brokers or any("0" not in addresses for addresses in brokers.values()):
            raise ProvisionError(f"missing cluster or master: {self.args.cluster}")
        return brokers

    def route(self, topic):
        output, errors = self.admin("topicRoute", "-t", topic)
        missing = f"CODE: 17  DESC: No topic route info in name server for the topic: {topic}"
        response = output + "\n" + errors
        # mqadmin returns zero even for many failures. Only its exact, topic-specific
        # broker response is evidence of absence. Connectivity and ACL errors fail.
        if any(line.endswith(missing) for line in response.splitlines()):
            if set(re.findall(r"CODE: (\d+)", response)) == {"17"}:
                return None
        if errors:
            raise ProvisionError(f"cannot query route for {topic}: {errors}")
        try:
            # Fastjson 5.5.1 writes broker ID keys as unquoted integers.
            route = json.loads(re.sub(r'(?m)^(\s*)(\d+):', r'\1"\2":', output))
        except ValueError as exc:
            raise ProvisionError(f"invalid route output for {topic}: {output}") from exc
        if not isinstance(route, dict):
            raise ProvisionError(f"invalid route output for {topic}: expected an object")
        return route

    def verify(self, topic, route, brokers):
        try:
            broker_rows = route["brokerDatas"]
            queue_rows = route["queueDatas"]
            route_brokers = {row["brokerName"]: row["brokerAddrs"] for row in broker_rows
                             if row["cluster"] == self.args.cluster}
            queues = {row["brokerName"]: (row["readQueueNums"], row["writeQueueNums"], row["perm"])
                      for row in queue_rows}
        except (KeyError, TypeError) as exc:
            raise ProvisionError(f"incomplete route for {topic}") from exc
        expected = dict.fromkeys(brokers, (self.args.queues, self.args.queues, READ_WRITE))
        if (len(broker_rows) != len(brokers) or len(queue_rows) != len(brokers)
                or route_brokers != brokers or queues != expected):
            raise ProvisionError(
                f"route drift for {topic}: actual brokers={route_brokers}, queues={queues}; "
                f"expected brokers={brokers}, queues={expected}"
            )
        print(f"MERCHANT_TOPIC {topic} brokers={route_brokers} queues={queues}", flush=True)

    def run(self):
        deadline = time.monotonic() + self.args.wait_for_broker
        while True:
            try:
                brokers = self.brokers()
                break
            except (ProvisionError, subprocess.TimeoutExpired):
                if time.monotonic() >= deadline:
                    raise
                time.sleep(1)
        # Verify both pre-existing routes before making any writes.
        missing = []
        for topic in TOPICS:
            route = self.route(topic)
            if route is None:
                missing.append(topic)
            else:
                self.verify(topic, route, brokers)
        for topic in missing:
            route = self.route(topic)
            if route is not None:
                self.verify(topic, route, brokers)
                continue
            self.require_absent_from_masters(topic, brokers)
            output, errors = self.admin("updateTopic", "-c", self.args.cluster, "-t", topic,
                                        "-r", str(self.args.queues), "-w", str(self.args.queues),
                                        "-p", str(READ_WRITE))
            expected = {addresses["0"] for addresses in brokers.values()}
            created = set(re.findall(r"(?m)^create topic to (\S+) success\.$", output))
            if errors or created != expected:
                raise ProvisionError(f"creation unconfirmed for {topic}: {errors or output}")
            print(f"MERCHANT_TOPIC_CREATED {topic} masters={sorted(created)}", flush=True)
            deadline = time.monotonic() + 15
            while True:
                route = self.route(topic)
                try:
                    if route is None:
                        raise ProvisionError(f"route did not propagate for {topic}")
                    self.verify(topic, route, brokers)
                    break
                except ProvisionError:
                    if time.monotonic() >= deadline:
                        raise
                    time.sleep(1)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--nameserver", required=True)
    parser.add_argument("--cluster", required=True)
    parser.add_argument("--queues", required=True, type=int)
    parser.add_argument("--wait-for-broker", type=int, default=0)
    parser.add_argument("broker_exec", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    if args.broker_exec and args.broker_exec[0] == "--":
        args.broker_exec.pop(0)
    if not args.broker_exec or args.queues < 1 or args.wait_for_broker < 0:
        parser.error("provide positive queues and a Broker container exec command after --")
    try:
        Provisioner(args).run()
    except (ProvisionError, subprocess.TimeoutExpired, OSError) as exc:
        print(f"Merchant topic provisioning failed: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
