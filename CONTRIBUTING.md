# Contributing

Start with the local demo in [English](README.en.md#start-the-storefront-and-admin-demo) or [中文](README.md#一键体验商城和后台). Use a demo database for shopping smoke tests, which create a test account, place an order against the seeded catalog, and approve a full refund using the seeded platform admin.

Run backend tests from the repository root, then package the service JARs separately. The order contract tests use the inventory and payment modules' test-time classpaths, while the runnable JARs use Spring Boot packaging.

```bash
mvn -B -ntp test
mvn -B -ntp -Dmaven.test.skip=true package
```

With the demo for your current revision running, test the shopping flow in Chromium:

```bash
cd ecommerce-web
npx playwright install chromium
PLAYWRIGHT_BASE_URL=http://127.0.0.1:3000 npx playwright test tests/e2e/full-shopping-flow-real.spec.ts
```

The smoke test uses the storefront at `http://127.0.0.1:3000` for shopping and the inventory service at `http://127.0.0.1:8083` for stock assertions. Set `PLAYWRIGHT_BASE_URL` and `PLAYWRIGHT_INVENTORY_URL` if your demo uses different addresses, for example when starting it with `DEMO_PORT_OFFSET`.

Set `PLAYWRIGHT_VERIFY_OUTBOX=1` to also exercise recovery from an expired Outbox send lease against the demo's MySQL and RocketMQ. If you set `DEMO_LOG_DIR` when starting the demo, pass the same directory to Playwright so it can find the Compose project and inventory log. CI enables this check and attaches test results and application logs when it fails.

For a pull request, describe the change and how you verified it. Update both READMEs when setup commands or supported workflows change.
