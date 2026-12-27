# Deploy a Test Mode demo with Render and Neon

**Status** — local image verified. No public deployment or provider uptime is asserted. Use synthetic accounts only. Read the [security assessment](DEPENDENCIES.md) before exposing the application. Open registration has no rate limit. Keep admin credentials private.

```mermaid
flowchart LR
    B[Browser] -->|HTTPS| R[Render TLS proxy]
    R -->|PORT| J[Java 21 Docker web service]
    J -->|JDBC verified TLS| N[(Neon PostgreSQL)]
    J -->|HTTPS API| P[Razorpay Test Mode]
    B -->|Hosted Checkout| P
    P -. signed delivery unverified .-> R
    W[Recovery while JVM runs] --> J
```

## Budget gate

Use a new, unbilled workspace with no payment method. Select only Hobby with Free compute and Neon Free. Stop if either dashboard requires a card, trial, purchase, paid add-on or nonzero estimate. Never enable paid overages. Terms and signup checks can change. A stable service hostname depends on keeping the service and account active. There is no permanent availability guarantee.

- [Render Free](https://render.com/docs/free) provides 750 instance hours per workspace per calendar month. One continuously active instance in a 31-day month would use 744. Idle services sleep after 15 minutes without incoming traffic. The next request wakes them. Files and sessions can disappear on sleep or restart. No laptop is required. Free Render Postgres expires after 30 days, so do not provision it.
- [Free compute](https://render.com/docs/compute-plans) has 0.1 CPU and 512 MB. Hobby includes [5 GB outbound](https://render.com/docs/outbound-bandwidth) and [500 starter build minutes](https://render.com/docs/build-pipeline) monthly. Without a payment method, exhausted quotas can suspend services or block builds. Outbound database and API traffic is subject to limits, including suspension for unusually high service-initiated traffic. SMTP restrictions do not cover PostgreSQL 5432 or HTTPS 443.
- [Neon Free](https://neon.com/pricing) advertises no card or time limit, 1 GB PostgreSQL storage, 100 CU-hours and 5 GB egress per project per month, up to 2 CU (8 GB RAM), and five-minute idle scale-to-zero. Compute sleep preserves stored data. Use the primary branch without expiry. Pick 0.25 CU minimum and a low maximum where offered. At 0.25 CU, 100 CU-hours allows about 400 active hours including idle tails. A constantly awake recovery worker could exceed this allowance. Monitor both dashboards. Stop the demo before exceeding limits.

## 1. Create the database

1. Sign in at [Neon Console](https://console.neon.tech/). Select **Free → New Project**. Choose a name, PostgreSQL 16 if available and a region near the Render region. Choose **Create project**. Use a fresh, empty database. Do not import local data.
2. Open **Connect**. Select the primary branch, read-write compute, database and owner role. Turn **Connection pooling** off for the direct endpoint. The app already has a three-connection Hikari pool. Copy the host, database name, role and raw password separately into Render’s environment editor. Keep credentials out of Git, screenshots, URLs and chat. See [Neon connection instructions](https://neon.com/docs/connect/connect-from-any-app).
3. The cloud profile constructs the following JDBC URL. Supply only the hostname for NEON_HOST and the bare database name for NEON_DATABASE. Use no URI prefix, password, path, port or query parameters in either field.

```text
jdbc:postgresql://${NEON_HOST}:5432/${NEON_DATABASE}?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory&connectTimeout=15
```

The driver verifies the server certificate and hostname against the JVM trust store. Do not turn certificate verification off. Pool minimum idle is zero, idle timeout 60 seconds, connection wait 30 seconds, keepalive disabled. Never run create-drop tests against Neon.

## 2. Create the service

1. Publish the reviewed deployment changes to the public main branch first. Open [Render Dashboard](https://dashboard.render.com/), select the free Hobby workspace, then **New → Web Service**. Connect only [the public repository](https://github.com/theharinaik/canteenpay) or use its public Git URL. A public URL integration requires manual deploys.
2. Choose **main**, Docker, root directory blank, Dockerfile path **./Dockerfile**, build context **.**, one **Free** instance. Use a region near Neon. Leave the Docker command empty. Choose manual deployment for budget control. No disk, worker, cron job, paid database or preview environment is needed.
3. In **Environment**, enter each value separately. Render manages PORT. Do not paste a local .env or set DB_URL, JDBC overrides or the dev profile.

| Variable | Value |
| --- | --- |
| SPRING_PROFILES_ACTIVE | cloud |
| NEON_HOST | Direct Neon hostname |
| NEON_DATABASE | Database name from Connect |
| DB_USERNAME | Neon role |
| DB_PASSWORD | Raw Neon role password |
| RAZORPAY_KEY_ID | Test Mode key ID beginning with rzp_test_ |
| RAZORPAY_KEY_SECRET | Matching Test Mode secret |
| RAZORPAY_WEBHOOK_SECRET | Separate secret matching the Test Mode subscription, or omit to disable delivery with HTTP 503 |
| CANTEENPAY_RECOVERY_ENABLED | true on this single service |

Use the Test Mode pair privately from the existing local credential store. No live keys. These values are runtime settings. The Dockerfile has no secret build arguments. Do not share application logs containing order identifiers.

4. Set **Health Check Path** to **/healthz**. This public liveness endpoint returns plain ok without querying the database. Use the [managed HTTPS hostname](https://render.com/docs/tls) behind the platform proxy. Forwarded headers assume a trusted edge. Do not expose the container port directly on an untrusted network.
5. Verify the zero-cost selection and click **Deploy Web Service**. Check Events and Logs for a successful startup. Copy the assigned HTTPS address only once the welcome page and /healthz work.

## 3. Verify before sharing

- In Neon SQL Editor run the following after startup. Expect eight application tables on a fresh database, five menu items, and TLS for active app connections. If the pool has drained, request the menu and check again. The SQL Editor may also have its own sessions.
```sql
SELECT table_name FROM information_schema.tables
WHERE table_schema = 'public' ORDER BY table_name;
SELECT count(*) FROM menu_items;
SELECT ssl, version FROM pg_stat_ssl
WHERE pid <> pg_backend_pid() AND ssl;
```
- Register two synthetic students. Confirm login, menu totals, order creation and history. A student should receive 403 at /admin/orders. For staff access register a separate synthetic account, then use the README role update in Neon SQL Editor (SQL only). Log out and in. Verify the admin list. Keep all accounts and payment identifiers private.
- Use only hosted Test Mode and simulated funds. Check a completed capture and matching order, then issue a full Test Mode refund and check its final state. A successful normal browser callback alone does not prove scheduled recovery. For a separate controlled missed-callback case confirm the order was CREATED before an authenticated worker result and PAID afterward. Do not treat a simulated gateway or local signature as hosted evidence.
- The scheduler starts about 15 seconds after initialization, checks up to 20 rows per batch and waits 60 seconds between batches. It uses existing authenticated list/fetch checks and locked writes. Only payment rows aged two minutes through 24 hours with CREATED orders qualify. While asleep no job runs. Wake the app with a normal visit and allow another sweep. Older or ambiguous payments require provider review before any retry. No artificial traffic or uptime monitor should prevent sleep.
- Restart the web service from Render. Sign in again and check that the same order remains. Leave it idle for over 15 minutes, revisit normally and time the wake. Check Metrics for memory, CPU and restarts, and Neon Usage for storage and compute. An app restart is distinct from an actual provider cold start.
- Historical hosted Test Mode checkout, recovery and refunds were verified separately. Genuine webhook delivery remains externally unverified. The webhook code has not changed.
- After verification, add the assigned address to the README and to **GitHub repository → About → gear icon → Website → Save changes**. Never publish credentials or the Neon connection URL.

## Local resource check

An isolated Docker test capped the JVM container at 0.1 CPU and 512 MiB with a separate temporary PostgreSQL 16.16 server and verified TLS. The process reached Spring startup in about 150 seconds and about 152 seconds after restart. Docker reported 242–243 MiB of container memory in samples after exercising the UI. These are local samples, not peak JVM measurements or Render metrics. The JVM heap is capped at 220 MiB. The configured port, HTTPS redirect, Secure / HttpOnly / SameSite=Lax cookies and liveness response were checked. The synthetic order remained visible after an application restart. Neither sleep/wake on Render nor live provider connectivity was tested.
