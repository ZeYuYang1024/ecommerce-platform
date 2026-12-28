from collections import Counter
import wire
import concurrent.futures as futures
import json, os, secrets, signal, socket, subprocess, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import requests

here = Path(__file__).resolve().parent
os.chdir(here / ".build" / ("old" if os.getenv("REPRO_OLD") else "."))
os.umask(0o077)
if not __debug__:
    raise SystemExit("Run without -O to enable all checks")
os.environ["NO_PROXY"] = "127.0.0.1"
host = "127.0.0.1"
services = ["member", "coupon", "payment", "order"]
process = {}
password = secrets.token_hex(24)
tokens = {
    f"checkout.v2.tokens.{a}-{b}-{op}": secrets.token_urlsafe(32)
    for a, b in [
        ("order", "member"),
        ("order", "coupon"),
        ("member", "order"),
        ("coupon", "order"),
        ("order", "payment"),
        ("payment", "order"),
        ("member", "payment"),
    ]
    for op in "quote prepare abort get source outcome refund seal legacy".split()
}
tokens["checkout.v2.snapshot-key"] = secrets.token_urlsafe(32)


def sql(statement):
    return subprocess.check_output(
        [
            "docker",
            "exec",
            "-i",
            container,
            "sh",
            "-c",
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -N -B ecommerce_order',
        ],
        input=statement,
        text=True,
    ).strip()


def wait(check, seconds=35):
    end = time.monotonic() + seconds
    while not check():
        if time.monotonic() > end:
            raise TimeoutError(check)
        time.sleep(0.3)


def init():
    def ready():
        return (
            subprocess.run(
                [
                    "docker",
                    "exec",
                    container,
                    "sh",
                    "-c",
                    'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -h127.0.0.1 -e "SELECT 1"',
                ],
                stderr=subprocess.DEVNULL,
            ).returncode
            == 0
        )

    wait(ready)
    docs = Path("docs") if os.getenv("REPRO_OLD") else here.parents[1] / "docs"
    migrations = docs / "sql/migrations"
    names = [
        "2026-05-17-merchant-marketing-tenant-columns",
        "2026-06-01-member-init",
        "2026-06-02-member-phase2a-init",
        "2026-06-02-order-points-reservation",
        "2026-11-28-buyer-after-sale",
        "2026-11-28-commerce-consistency",
        "2026-11-28-checkout-operations",
        "2026-11-29-order-coupon-checkout",
        "2026-11-28-fulfillment-refund-integrity",
        "2026-11-29-seckill-stock-release",
        "2026-05-28-transactional-outbox",
        *["2026-12-27-checkout-" + s for s in services],
    ]
    # Payment migration expects its own schema to be selected.
    files = [
        docs / "init.sql",
        *[migrations / (n + ".sql") for n in names],
        here / "seed.sql",
    ]
    subprocess.run(
        [
            "docker",
            "exec",
            "-i",
            container,
            "sh",
            "-c",
            'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql',
        ],
        check=True,
        stdout=subprocess.DEVNULL,
        input="\n".join(
            (
                "USE ecommerce_payment;\n"
                + (migrations / "2026-05-28-transactional-outbox.sql").read_text()
                + "\n"
                if "checkout-payment" in f.name
                else "USE ecommerce_order;\n"
                if "outbox" in f.name
                else ""
            )
            + f.read_text()
            for f in files
        ),
        text=True,
    )
    print(sql("select version(),@@transaction_isolation"))


def port():
    with socket.socket() as sock:
        sock.bind((host, 0))
        return sock.getsockname()[1]


ports = {s: port() for s in services}
url = {s: f"http://{host}:{p}" for s, p in ports.items()}
fault = {}
captured = {}


class Relay(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        dest = self.server.dest
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        headers = {
            k: v
            for k, v in self.headers.items()
            if k.lower()
            in ["content-type", "x-checkout-token", "x-checkout-generation"]
        }
        op = self.path.split("/")[-1]
        if dest == "product":
            data = [
                dict(
                    skuId=11,
                    spuId=22,
                    merchantId=7,
                    skuName="sku",
                    spuName="item",
                    price=20,
                    spuStatus=1,
                    image="img",
                )
            ]
        else:
            args = (self.command, url[dest] + self.path)
            kw = dict(data=body, headers=headers, timeout=15)
            captured[dest, op] = (args, kw)
            hook = fault.pop((dest, op), None)
            if hook:
                hook("before")
            try:
                response = requests.request(*args, **kw)
            except requests.ConnectionError:
                return self.reply(503, b"{}")
            if hook and hook("after"):
                return
            return self.reply(response.status_code, response.content)
        self.reply(200, json.dumps(dict(code=200, data=data)).encode())

    do_GET = do_POST

    def reply(self, status, content):
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.end_headers()
        try:
            self.wfile.write(content)
        except OSError:
            pass


peers = {}
for s in ["product", "member", "coupon", "payment"]:
    server = ThreadingHTTPServer((host, 0), Relay)
    server.dest = s
    threading.Thread(target=server.serve_forever, daemon=True).start()
    peers[s] = f"http://{host}:{server.server_port}"


def launch(s):
    dbport = relay.server_address[1] if s == "order" else mysql_port
    cfg = {
        "spring.datasource.url": f"jdbc:mysql://{host}:{dbport}/ecommerce_{s}?sslMode=DISABLED&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai",
        "spring.datasource.password": password,
        "server.address": host,
        "server.port": ports[s],
        "spring.cloud.nacos.discovery.enabled": False,
        "spring.cloud.nacos.discovery.register-enabled": False,
        "spring.boot.admin.client.enabled": False,
        "spring.cloud.nacos.discovery.server-addr": host + ":1",
        "spring.autoconfigure.exclude": "org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration",
        "spring.data.redis.host": host,
        "spring.data.redis.port": 1,
        "rocketmq.name-server": host + ":1",
        "checkout.v2.enabled": True,
        "checkout.v2.order-url": url["order"],
        "checkout.v2.payment-url": peers["payment"],
        "spring.datasource.druid.stat-view-servlet.enabled": False,
        "management.endpoints.web.exposure.include": "health",
        **tokens,
    }
    for key in ["ecommerce-order", "paymentCheckoutSource"]:
        cfg["spring.cloud.openfeign.client.config." + key + ".url"] = url["order"]
    cfg["checkout.v2.coupon-retry-ms"] = 500
    for name in peers:
        for key in ["checkout" + name.title(), "ecommerce-" + name]:
            cfg["spring.cloud.openfeign.client.config." + key + ".url"] = peers[name]
    jar = next(Path(f"ecommerce-{s}/target").glob("*.jar"))
    env = dict(
        PATH=os.environ["PATH"],
        HOME=os.getcwd(),
        SPRING_APPLICATION_JSON=json.dumps(cfg),
        SERVICE_CLASS=f"com.ecommerce.{s}.{s.title()}Application",
    )
    with open(s + ".log", "ab") as log:
        process[s] = subprocess.Popen(
            [
                "java",
                "-XX:ActiveProcessorCount=3",
                "-Xmx384m",
                "-Duser.timezone=Asia/Shanghai",
                "-Dloader.path=driver",
                "-Dloader.main=Harness",
                "-cp",
                str(jar),
                "org.springframework.boot.loader.launch.PropertiesLauncher",
            ],
            env=env,
            stdin=subprocess.PIPE,
            stdout=log,
            stderr=log,
        )


def ready(s):
    if process[s].poll() is not None:
        raise RuntimeError("see " + s + ".log")
    try:
        with socket.create_connection((host, ports[s]), timeout=0.3):
            return True
    except OSError:
        return False


def gate(generation, enabled):
    p = process["order"]
    p.stdin.write(f"{generation} {str(enabled).lower()}\n".encode())
    p.stdin.flush()
    wait(
        lambda: (
            sql("select generation from checkout_gate where bucket_id=1")
            == str(generation + 1)
        )
    )


base = url["order"] + "/api/v1/orders"
attempt = "/checkout-attempts"


def call(path="", body=None, user=701, v2=True, method=None):
    headers = {"X-User-Id": str(user)}
    if v2:
        headers["X-Checkout-Version"] = "2"
    r = requests.request(
        method or ("POST" if body is not None else "GET"),
        base + path,
        json=body,
        headers=headers,
        timeout=20,
    )
    return r.status_code, r.json()


def issue(n, coupon=None, points=200):
    body = dict(
        items=[dict(skuId=11, quantity=1)],
        receiverName="test",
        receiverPhone="13000000000",
        receiverAddress="test",
        usePoints=bool(points),
        pointsToUse=points,
        userCouponId=coupon,
    )
    status, r = call(attempt, dict(issueNonce=n, request=body))
    assert r["code"] == 200, r
    return dict(body, clientRequestId=r["data"]["clientRequestId"])


def record(body):
    return f"select order_no from checkout_route where client_request_id='{body['clientRequestId']}'"


def state(body):
    return sql(f"select decision from checkout_intent where order_no=({record(body)})")


def check(body, amount="17.00"):
    wait(lambda: state(body) == "COMMIT")
    no = sql(record(body))
    counts = sql(
        ";".join(
            f"select count(*) from {table} where {col}='{no}'"
            for table, col in [
                ("`order`", "order_no"),
                ("order_item", "order_no"),
                ("checkout_outcome", "order_no"),
                ("message_outbox", "topic='order-created' and aggregate_id"),
            ]
        )
    )
    assert counts == "1\n1\n1\n1", counts
    assert sql(f"select total_amount from `order` where order_no='{no}'") == amount
    if amount == "17.00":
        for s in ["member", "coupon"]:
            assert (
                sql(
                    f"select state from ecommerce_{s}.checkout_branch where order_no='{no}'"
                )
                == "HELD"
            )
    for _ in range(2):
        r = call(body=body)[1]
        assert r["code"] == 200 and r["data"]["orderNo"] == no, r
    print("COMMIT", no, amount)
    return no


def balance():
    return int(
        sql(
            "select available_points from ecommerce_member.member_profile where user_id=701"
        )
    )


def cancel(no):
    orderid = sql(f"select id from `order` where order_no='{no}'")
    assert call("/" + orderid + "/cancel", method="PUT")[1]["code"] == 200
    for s in ["member", "coupon"]:
        wait(
            lambda: (
                sql(
                    f"select state from ecommerce_{s}.checkout_branch where order_no='{no}'"
                )
                == "RELEASED"
            )
        )


def suite():
    gate(1, True)
    body = issue("first", 901)
    assert issue("first", 901) == body
    key = body["clientRequestId"]
    for resp in [call("/checkout/" + key), call(body=body, v2=False)]:
        assert resp[0] == resp[1]["code"] == 503, resp
    assert call(attempt + "/" + key, user=702)[1]["code"] != 200
    print("first", call(body=body)[1]["code"])
    check(body)
    assert call(body=dict(body, pointsToUse=100))[1]["code"] == 40010020
    # 80 of the first reservation's 200 points have expired.
    first = sql(record(body))
    sql(f"""update ecommerce_member.points_consume_detail d
        join ecommerce_member.points_reservation r on d.reservation_id=r.id
        set d.expire_at=now()-interval 1 day where r.order_no='{first}' and d.consume_points=80""")
    cancel(first)
    assert balance() == 2920
    print("partial expiry", balance())

    zero = issue("zero", 901, 1900)
    call(body=zero)
    zero_no = check(zero, "0.00")
    assert balance() == 1020
    cancel(zero_no)
    assert balance() == 2920
    sql("update ecommerce_coupon.coupon_template set discount_amount=20 where id=1")
    pure = issue("pure", 901, 0)
    print("pure coupon", call(body=pure)[1]["code"], state(pure))
    assert state(pure) == "ABORT"
    assert (
        sql(
            f"select required_mask from checkout_intent where order_no=({record(pure)})"
        )
        == "0"
    )
    sql("update ecommerce_coupon.coupon_template set discount_amount=1 where id=1")
    for mode, coupon in [("before", 902), ("after", 903)]:
        body = issue(mode, coupon)
        relay.hit.clear()
        relay.mode = mode
        status, r = call(body=body)
        print("COMMIT wire", mode, status, r["code"], state(body))
        assert relay.hit.is_set()
        check(body)
    # Drop a committed member receipt after an actual Feign read timeout.
    body = issue("timeout", 904)
    observed = threading.Event()

    def timeout(phase):
        if phase == "after":
            if (
                sql(
                    f"select state from ecommerce_member.checkout_branch where order_no=({record(body)})"
                )
                == "HELD"
            ):
                observed.set()
            time.sleep(3)
            return True

    fault["member", "prepare"] = timeout
    start = time.monotonic()
    status, r = call(body=body)
    print("member timeout", status, round(time.monotonic() - start, 2))
    assert observed.is_set() and status == r["code"] == 503
    check(body)

    # Kill all JVMs with the coupon response still in flight.
    body = issue("crash", 905)
    held = threading.Event()
    release = threading.Event()

    def suspend(phase):
        if phase == "after":
            held.set()
            release.wait(18)
            return True

    fault["coupon", "prepare"] = suspend
    with futures.ThreadPoolExecutor(1) as pool:
        pending = pool.submit(call, body=body)
        assert held.wait(6)
        for s in ["member", "coupon", "order"]:
            assert (
                sql(
                    f"select state from ecommerce_{s}.checkout_branch where order_no=({record(body)})"
                )
                == "HELD"
                if s != "order"
                else state(body) == "OPEN"
            )
        for s in reversed(services):
            kill(s)
        release.set()
        try:
            pending.result()
        except requests.ConnectionError:
            pass
        else:
            raise AssertionError("expected disconnected buyer")
        wait(
            lambda: (
                sql(
                    "select count(*) from information_schema.processlist where db like 'ecommerce_%' and id<>connection_id()"
                )
                == "0"
            )
        )
        for s in services:
            launch(s)
        wait(lambda: all(ready(s) for s in services))
    print("restart after SIGKILL")
    check(body)

    # Close only, then test an order cancellation and reuse the released coupon.
    closed = issue("closed", 906)
    path = attempt + "/" + closed["clientRequestId"] + "/close"
    for _ in range(2):
        assert call(path, {})[1]["data"]["state"] == "ABORT"
    assert call(body=closed)[1]["code"] != 200
    assert (
        sql(
            f"select required_mask from checkout_intent where order_no=({record(closed)})"
        )
        == "0"
    )
    no = sql(record(body))
    cancel(no)
    old = captured["coupon", "prepare"]
    body = issue("reuse", 905)
    call(body=body)
    no = check(body)
    requests.request(*old[0], **old[1])
    assert sql("select order_no from ecommerce_coupon.user_coupon where id=905") == no

    # Concurrent buyers for one authorization, then independent orders.
    with futures.ThreadPoolExecutor(12) as pool:
        bodies = list(pool.map(lambda _: issue("parallel", 906), range(12)))
        assert len({b["clientRequestId"] for b in bodies}) == 1
        started = time.monotonic()
        responses = list(pool.map(lambda b: call(body=b), bodies * 4))
        print(
            "same key 48",
            round(time.monotonic() - started, 3),
            Counter(r[1]["code"] for r in responses),
        )
        assert all(r[1]["code"] in (200, 503) for r in responses)
        check(bodies[0])

        def load(i):
            t = time.monotonic()
            b = issue("load" + str(i), points=0)
            resp = call(body=b)
            return time.monotonic() - t, resp[1]["code"]

        started = time.monotonic()
        results = list(pool.map(load, range(60)))
        times = sorted(t for t, c in results)
        print(
            "60 distinct",
            round(time.monotonic() - started, 3),
            "p50/p95/max",
            times[29],
            times[56],
            times[-1],
            Counter(c for t, c in results),
        )
        assert all(c in (200, 503) for t, c in results), results
        wait(
            lambda: (
                sql(
                    "select count(*) from checkout_intent join checkout_route using(intent_id) where issue_nonce like 'load%' and decision='COMMIT'"
                )
                == "60"
            )
        )

    # Stop while the coupon request is still in the relay.
    registered = issue("registered", 907)
    body = issue("stop", 908)
    entered = threading.Event()
    resume = threading.Event()

    def delay(phase):
        if phase == "before":
            entered.set()
            resume.wait(40)

    fault["coupon", "prepare"] = delay
    with futures.ThreadPoolExecutor(1) as pool:
        pending = pool.submit(call, body=body)
        assert entered.wait(6)
        delayed = captured["coupon", "prepare"]
        gate(2, False)
        print("gate OFF", sql("select now(6),max(decided_at) from checkout_intent"))
        assert (
            call(
                attempt,
                dict(
                    issueNonce="off",
                    request={k: v for k, v in body.items() if k != "clientRequestId"},
                ),
            )[1]["code"]
            != 200
        )
        wait(lambda: state(body) == "ABORT" and state(registered) == "ABORT")
        wait(
            lambda: (
                sql(
                    f"select count(*) from checkout_work join checkout_intent using(intent_id) where order_no=({record(body)}) and kind like 'UNDO%' and state='DONE' and receipt_hash is not null"
                )
                == "2"
            )
        )
        resume.set()
        print("stopped POST", pending.result()[1]["code"])
    gate(3, True)
    for b in [body, registered]:
        for _ in range(2):
            assert call(body=b)[1]["code"] not in (200, 503)
    replacement = issue("replacement", 908)
    call(body=replacement)
    no = check(replacement)
    requests.request(*delayed[0], **delayed[1])
    assert sql("select order_no from ecommerce_coupon.user_coupon where id=908") == no
    assert balance() == 1720, balance()
    # A and B both receive a valid quote. The second claim sees a locked or used coupon.
    contenders = [issue("race" + str(i), 909) for i in range(2)]
    barrier = threading.Barrier(2, timeout=5)

    def meet(phase):
        if phase == "after":
            barrier.wait()

    fault["coupon", "quote"] = meet
    with futures.ThreadPoolExecutor(2) as pool:
        a = pool.submit(call, body=contenders[0])
        wait(lambda: barrier.n_waiting == 1, 3)
        fault["coupon", "quote"] = meet
        b = pool.submit(call, body=contenders[1])
        print("coupon race", a.result()[1]["code"], b.result()[1]["code"])
    wait(lambda: sorted(state(c) for c in contenders) == ["ABORT", "COMMIT"])
    wait(lambda: balance() == 1520)
    winner = check(next(c for c in contenders if state(c) == "COMMIT"))
    assert (
        sql("select order_no from ecommerce_coupon.user_coupon where id=909") == winner
    )
    # Queue repair after losing an already acknowledged notification.
    predicate = f"intent_id=(select intent_id from checkout_intent where order_no='{winner}') and kind='NOTIFY_MEMBER'"
    done = f"select count(*) from checkout_work where {predicate} and state='DONE' and acked_revision=target_revision and receipt_hash is not null"
    wait(lambda: sql(done) == "1")
    assert sql(f"delete from checkout_work where {predicate};select row_count()") == "1"
    wait(lambda: sql(done) == "1")
    assert balance() == 1520
    print("notification repaired")
    # Old paths must go through generation and authenticated reverse lookups.
    for key, coupon in [("legacy", 901), (None, 907)]:
        legacy = dict(body, clientRequestId=key, userCouponId=coupon)
        status, result = call(body=legacy, v2=False)
        print("legacy", key, status, result["code"])
        assert result["code"] == 200, result
        no = result["data"]["orderNo"]
        assert (
            sql(f"select phase from checkout_route where order_no='{no}'") == "CREATED"
        )
        assert (
            sql(f"select order_no from ecommerce_coupon.user_coupon where id={coupon}")
            == no
        )
    assert balance() == 1120
    print(
        "final",
        sql(
            "select decision,count(*) from checkout_intent group by decision; select available_points from ecommerce_member.member_profile where user_id=701"
        ),
    )


def deliver(s, bean, message):
    tag = secrets.token_hex(8)
    p = process[s]
    p.stdin.write(f"{tag} {bean} {message}\n".encode())
    p.stdin.flush()
    log = Path(s + ".log")
    wait(lambda: tag in log.read_text())
    assert "ACK-" + tag in log.read_text(), (s, bean)


def finance():
    old = bool(os.getenv("REPRO_OLD"))
    for legacy, cid in [(True, 910), (False, 911)]:
        starting = balance()
        b = issue("finance" + str(cid), cid)
        if legacy:
            call(attempt + "/" + b["clientRequestId"] + "/close", {})
            b["clientRequestId"] = "legacy-finance"
        result = call(body=b, v2=not legacy)[1]
        assert result["code"] == 200, result
        no = result["data"]["orderNo"]
        print("finance", legacy, no)

        def event(db, topic):
            value = sql(
                f"select payload_json from ecommerce_{db}.message_outbox where topic='{topic}' and json_unquote(json_extract(payload_json,'$.orderNo'))='{no}' limit 1"
            )
            assert value, topic
            return value

        def field(db, table, expr):
            return sql(
                f"select {expr} from ecommerce_{db}.{table} where order_no='{no}'"
            )

        def status():
            return field("order", "`order`", "status")

        def reservation():
            return field("member", "points_reservation", "status")

        r = requests.post(
            url["payment"] + "/api/v1/payment/pay",
            headers={"X-User-Id": "701"},
            json=dict(orderNo=no, amount=17),
            timeout=10,
        ).json()
        assert r["code"] == 200, r
        paid = event("payment", "order-paid")
        deliver("member", "orderPaidConsumer", paid)
        wake = field("member", "checkout_wakeup", "count(*)")
        print("member first", status(), reservation(), wake)
        assert status() == "0" and reservation() == "RESERVED"
        if legacy:
            assert wake == ("0" if old else "1")
        deliver("order", "orderPaidConsumer", paid)
        assert status() == "1"
        deliver("member", "checkoutDriver", "reconcile")
        print("accepted", reservation(), balance())
        if legacy and old:
            assert reservation() == "RESERVED"
        elif not old:
            wait(lambda: reservation() == "CONSUMED" and balance() == starting - 183)
        else:
            wait(lambda: reservation() != "RESERVED")
        deliver(
            "order", "orderPaidConsumer", json.dumps(dict(json.loads(paid), status=4))
        )
        assert status() == "4"
        deliver(
            "payment",
            "compensationRefundConsumer",
            event("order", "order-refund-required"),
        )
        refund = event("payment", "order-refunded")
        data = json.loads(refund)
        print("refund", data["refundNo"], data["idempotencyKey"], data["refundAmount"])
        assert data["idempotencyKey"] == "compensation-refund:" + no
        assert (
            data["refundAmount"] == 17
            and data["refundType"] == "FULL"
            and data["refundStatus"] == "SUCCESS"
        )
        assert (
            field("payment", "checkout_refund_evidence", "refund_no")
            == data["refundNo"]
        )
        assert field("payment", "checkout_refund_attempt", "request_key") == no
        for _ in range(2):
            deliver("order", "afterSaleRefundedConsumer", refund)
            if not legacy or not old:
                deliver("member", "orderRefundedConsumer", refund)
        print("order result", status())
        if not old:
            wait(lambda: status() == "5")
        if legacy:
            deliver("coupon", "couponReleaseListener", event("order", "coupon-release"))
            time.sleep(1)
            print(
                "legacy coupon",
                sql("select status from ecommerce_coupon.user_coupon where id=910"),
            )
            if not old:
                wait(
                    lambda: (
                        sql(
                            "select status from ecommerce_coupon.user_coupon where id=910"
                        )
                        == "0"
                    )
                )
            if old:
                assert (
                    sql("select status from ecommerce_coupon.user_coupon where id=910")
                    == "1"
                )
            else:
                wait(lambda: balance() == starting)
                print("legacy restored", balance())
        else:

            def ledger():
                return field(
                    "member",
                    "member_order_finance",
                    "spent,restored,reward,reward_reversed,growth,growth_reversed",
                )

            print("ledger", ledger())
            if old:
                assert status() != "5"
            else:
                wait(lambda: ledger() == "200\t200\t17\t17\t17\t17")
                for s in ["member", "order"]:
                    assert field(s, "checkout_refund", "refund_no") == data["refundNo"]
                wait(
                    lambda: (
                        balance() == starting
                        and sql(
                            "select status from ecommerce_coupon.user_coupon where id=911"
                        )
                        == "0"
                    )
                )
                print("settled", ledger())


def manual(cid, amounts, targets):
    before = balance()
    b = issue("manual" + str(cid), cid)
    order = call(body=b)[1]["data"]
    no = order["orderNo"]
    admin = url["payment"] + "/api/v1/admin"

    def event(db, topic, key):
        result = sql(
            f"select payload_json from ecommerce_{db}.message_outbox where topic='{topic}' and aggregate_id='{key}'"
        )
        assert result, (topic, key)
        return result

    def status():
        return sql(f"select status from `order` where order_no='{no}'")

    def ledger():
        return sql(
            f"select spent,restored,reward,reward_reversed,growth,growth_reversed from ecommerce_member.member_order_finance where order_no='{no}'"
        )

    res = requests.post(
        url["payment"] + "/api/v1/payment/pay",
        headers={"X-User-Id": "701"},
        json=dict(orderNo=no, amount=17),
        timeout=10,
    ).json()
    assert res["code"] == 200, res
    paid = event("payment", "order-paid", no)
    early = len(amounts) == 1
    if not early:
        deliver("order", "orderPaidConsumer", paid)
        deliver("member", "orderPaidConsumer", paid)
        wait(lambda: balance() == before - 183)
    for i, (amount, target) in enumerate(zip(amounts, targets)):
        key = "r" + str(i)
        res = requests.post(
            admin + "/payment/" + no + "/refund",
            json=dict(clientRequestId=key, reason="test", amount=amount),
            timeout=10,
        ).json()
        print("manual", cid, amount, status(), res["code"])
        assert res["code"] == 200, res
        request = event("order", "after-sale-refund-requested", no + ":" + key)
        deliver("payment", "afterSaleRefundRequestConsumer", request)
        refund = event("payment", "order-refunded", no + ":" + key)
        assert json.loads(refund)["refundStatus"] == "SUCCESS", refund
        for _ in range(2):
            deliver("order", "afterSaleRefundedConsumer", refund)
            if not early:
                deliver("member", "orderRefundedConsumer", refund)
        if early:
            import broker

            def apply_retry(payload):
                deliver("member", "orderRefundedConsumer", payload)
                wait(lambda: ledger().split()[1:2] == ["200"])
                assert balance() == before

            broker.redeliver(refund, apply_retry)
        wait(lambda: ledger().split()[1:2] == [str(target)])
        print("applied", ledger())
    wait(lambda: status() == "5")
    if early:
        for s in ["order", "member"]:
            deliver(s, "orderPaidConsumer", paid)
    assert status() == "5" and balance() == before
    assert ledger().split() == ["200", "200"] + (["0"] if early else ["17"]) * 4
    assert (
        sql(f"select order_no from ecommerce_coupon.user_coupon where id={cid}") == no
    )
    for db in ["order", "member"]:
        assert sql(
            f"select count(*) from ecommerce_{db}.checkout_refund where order_no='{no}'"
        ) == str(len(amounts))
    return no


def settle(no):
    sql(f"""update ecommerce_payment.payment set paid_at='2025-01-01 23:59:59' where order_no='{no}';
    update ecommerce_payment.refund set created_at='2025-01-02 00:00:00' where order_no='{no}'""")
    for day, expected in [(1, (1, 17, 0, 0)), (2, (0, 0, 3, 17))]:
        for _ in range(2):
            r = requests.post(
                url["payment"] + "/api/v1/admin/settlements",
                params={"date": f"2025-01-0{day}"},
                timeout=10,
            ).json()
            assert r["code"] == 200, r
            actual = tuple(
                r["data"]["total" + key]
                for key in [
                    "PaymentCount",
                    "PaymentAmount",
                    "RefundCount",
                    "RefundAmount",
                ]
            )
            print("settlement", day, actual)
            assert actual == expected


def drain():
    def backlog():
        return sql("""select count(*) from ecommerce_member.checkout_wakeup;
        select count(*) from checkout_work where state<>'DONE' or acked_revision<target_revision and kind like 'NOTIFY%';
        select count(*) from checkout_payment_gap;
        select count(*) from ecommerce_coupon.checkout_coupon_inbox where state<>'DONE';
        select count(*) from `order` where manual_refund_key is not null or (status=4 and payment_refund_required=1)""").split()

    print("pending", backlog())
    try:
        wait(lambda: backlog() == ["0"] * 5, 40)
    finally:
        print("final pending", backlog())


def kill(s):
    process[s].kill()
    process[s].wait()


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: exit(1))
    container = subprocess.check_output(
        [
            "docker",
            "run",
            "--label",
            "checkout-v2.integration=local",
            "--rm",
            "-d",
            "--tmpfs",
            "/var/lib/mysql:rw,size=1g",
            "-p",
            host + "::3306",
            "-e",
            "MYSQL_ROOT_PASSWORD",
            "-e",
            "TZ=Asia/Shanghai",
            "mysql:8.4",
            "--skip-log-bin",
        ],
        env=dict(os.environ, MYSQL_ROOT_PASSWORD=password),
        text=True,
    ).strip()
    try:
        mysql_port = int(
            subprocess.check_output(["docker", "port", container, "3306/tcp"]).split(
                b":"
            )[-1]
        )
        init()
        relay = wire.start(mysql_port)
        for s in services:
            Path(s + ".log").unlink(missing_ok=True)
            launch(s)
        wait(lambda: all(ready(s) for s in services), 60)
        if os.getenv("FOCUS") or os.getenv("REPRO_OLD"):
            gate(1, True)
        else:
            suite()
        finance()
        if not os.getenv("REPRO_OLD"):
            manual(912, [17], [200])
            settle(manual(913, [3, 4, 10], [35, 82, 200]))
            drain()
    finally:
        for s in process:
            kill(s)
        subprocess.run(["docker", "rm", "-f", container], check=True)
