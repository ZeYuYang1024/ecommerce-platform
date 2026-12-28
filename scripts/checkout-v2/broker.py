import base64
import subprocess
import secrets


def redeliver(payload, apply):
    image = "ecommerce-local/rocketmq:5.5.1"
    script = """set -e
    export JAVA_OPT_EXT='-Xms128m -Xmx256m -XX:ActiveProcessorCount=2 -XX:MaxDirectMemorySize=256m'
    echo 'brokerIP1=127.0.0.1
brokerName=isolated
registerNameServerPeriod=5000
autoCreateTopicEnable=true
mappedFileSizeCommitLog=16777216
diskMaxUsedSpaceRatio=99' >/tmp/test.conf
    sh mqnamesrv >/tmp/ns.log 2>&1 &
    sleep 3
    sh mqbroker -n 127.0.0.1:9876 -c /tmp/test.conf >/tmp/broker.log 2>&1 || sleep 120"""
    net = "checkout-" + secrets.token_hex(8)
    subprocess.check_call(["docker", "network", "create", "--internal", net])
    cid = subprocess.check_output(
        [
            "docker",
            "run",
            "--rm",
            "--pull=never",
            "--network",
            net,
            "-d",
            image,
            "sh",
            "-c",
            script,
        ],
        text=True,
    ).strip()
    try:
        subprocess.run(["docker", "cp", "RetryProbe.class", cid + ":/tmp/"], check=True)
        cmd = """for i in $(seq 1 40); do grep -q 'boot success' /tmp/broker.log 2>/dev/null && break; sleep 1; done
        sh mqadmin updateTopic -n 127.0.0.1:9876 -b 127.0.0.1:10911 -t order-refunded -r 1 -w 1 || exit 1
        sh mqadmin updateTopic -n 127.0.0.1:9876 -b 127.0.0.1:10911 -t %RETRY%isolatedMember -r 1 -w 1 || exit 1
        sleep 2
        exec java -XX:ActiveProcessorCount=2 -cp '/tmp:/opt/rocketmq/lib/*' RetryProbe"""
        with (
            open("mq.log", "a") as log,
            subprocess.Popen(
                ["timeout", "160", "docker", "exec", "-i", cid, "sh", "-c", cmd],
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=log,
                text=True,
            ) as p,
        ):
            encoded = base64.b64encode(payload.encode()).decode()
            p.stdin.write(encoded + "\n")
            p.stdin.flush()
            attempts = []
            for line in p.stdout:
                if not line.startswith("DELIVERY "):
                    log.write(line)
                    continue
                _, attempt, data = line.split()
                assert data == encoded
                attempts.append(int(attempt))
                apply(base64.b64decode(data).decode())
                print("broker applied", attempt)
                p.stdin.write("applied\n")
                p.stdin.flush()
            assert p.wait() == 0 and attempts == [0, 1], attempts
    except Exception:
        with open("mq.log", "a") as log:
            subprocess.run(
                ["docker", "exec", cid, "tail", "-25", "/tmp/broker.log"], stdout=log
            )
        raise
    finally:
        subprocess.run(["docker", "rm", "-f", cid], check=True)
        subprocess.run(["docker", "network", "rm", net], check=True)
