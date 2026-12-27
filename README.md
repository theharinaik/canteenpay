# CanteenPay

A college canteen ordering application built with **Java 21, Spring Boot 3.5.16, PostgreSQL 16 and Razorpay Test Mode**. Students can order ahead, review a server-calculated total and track payment status. Staff can search orders and reconcile full refunds.

The central engineering problem is a missing or duplicated payment confirmation. CanteenPay checks the gateway independently of the browser and serializes competing state changes under an order lock.

[Run locally](#local-setup) · [Tests](#verification) · [Security review](docs/DEPENDENCIES.md) · [Attribution](docs/ATTRIBUTION.md)

![Desktop student menu](docs/screenshots/desktop-menu.png)

## Online demonstration

[Render Free and Neon Free setup, environment variables and verification](docs/DEPLOYMENT.md)

The Docker image uses Java 21 and the cloud profile. Render provides the HTTPS proxy and PORT. Neon stores orders over verified TLS. Free services sleep and can take several minutes to wake. Payment recovery runs only while the JVM is awake. A live URL has not been verified.

## Workflows

- **Student** — register, sign in, choose quantities, review the receipt, pay through hosted Test Mode Checkout and revisit My orders.
- **Administrator** — search by email or order ID, filter and paginate orders, inspect payment details, request a full refund with a reason and check its status.
- **Access control** — registration always creates a student. Owner-scoped UUID queries return 404 for other students’ orders. Both route and service authorization protect administration.

Spring MVC and Thymeleaf render HTML with local CSS, JavaScript and SVGs. Spring Security manages login, BCrypt, cookie sessions, CSRF and a content security policy. Spring Data JPA and Hibernate persist the domain model.

## Architecture Overview

```mermaid
flowchart LR
  B[Student or admin browser] --> S[Spring Security]
  S --> M[MVC controllers]
  M --> V[Thymeleaf views]
  V --> B
  M --> A[Application services]
  A --> J[JPA repositories]
  J --> D[(PostgreSQL)]
  A --> G[Razorpay SDK]
  G --> R[Razorpay Test Mode]
  B -->|Hosted Checkout| R
  R -. signed webhook route .-> S
  W[Scheduled recovery] --> A
```

The application serves HTML forms and redirects. The webhook is a machine-facing POST endpoint. The dashed route shows the intended integration. Genuine provider delivery remains unverified.

## Database relationships

```mermaid
erDiagram
    USERS ||--o{ ORDERS : owns
    ORDERS ||--|{ ORDER_ITEMS : contains
    MENU_ITEMS ||..o{ ORDER_ITEMS : snapshot
    ORDERS ||--o| PAYMENTS : has
    ORDERS ||--o| REFUNDS : has
    USERS ||--o{ REFUNDS : requests
    USERS ||--o{ ADMIN_ACTIONS : performs
    ORDERS ||..o{ ADMIN_ACTIONS : referenced
    WEBHOOK_EVENTS {
        string event_id UK
        string event_type
        timestamp processed_at
    }
```

Dashed lines show logical references by menu item ID and public order UUID. Webhook receipts are independent because an event can refer to an unknown order.

Prices are stored as integer paise. The server reloads menu entries, checks availability and quantities and snapshots the item name and price. Checked arithmetic and database constraints protect line totals. The order, provider order ID and successful payment ID each have uniqueness constraints in the payment table.

## Payment lifecycle

```mermaid
flowchart TD
  A[CREATED] --> B[Create or reuse gateway order]
  B --> C[Hosted Checkout]
  C --> D[Signed callback and authenticated fetch]
  C -.-> E[Verified capture webhook]
  A --> F[Scheduled list and fetch]
  D --> G{Matching capture under order lock?}
  E --> G
  F --> G
  G -->|Yes| H[PAID]
  G -->|No capture| I[Keep existing state and review or retry]
  H --> J[Admin requests full refund]
  J --> K[PENDING refund]
  K -->|Processed| L[REFUNDED]
  K -->|Uncertain| M[Check ID or receipt]
  M --> K
  K -->|Definite failure| N[FAILED refund, order still PAID]
```

### Capture and recovery

1. Pay now locks the student’s order and creates or reuses a gateway order for the stored INR total. Checkout receives the public key ID. The secret stays on the server.
2. The callback requires CSRF protection and an HMAC over the stored gateway order ID and payment ID. An authenticated API fetch checks identity, amount, currency and captured status. The final transaction locks and rechecks the order.
3. If the callback is lost, the worker lists attempts, requires a single matching capture and independently fetches it. Failed attempts leave the order open for retry. Work is limited to 20 payment rows per sweep, aged two minutes to 24 hours, on CREATED orders. Older cases require manual review.
4. Recovery starts after 15 seconds with a default 60-second delay between sweeps. It defaults on in dev, requires CANTEENPAY_RECOVERY_ENABLED=true in cloud and stays off in test. Use one worker because its cursor is in memory.
5. Only POST /webhooks/razorpay receives provider events. The route is exempt from CSRF and verifies HMAC over the raw body before parsing, caps input at 64 KiB and deduplicates event IDs. **Genuine provider webhook delivery remains externally unverified.**

### Full refunds

An admin request locks a paid order and persists a pending refund, unique receipt and audit entry. Outside the transaction the service looks for an existing refund before submitting. A second transaction reconciles the response. Uncertain results stay pending for lookup by provider ID or receipt. Only confirmed processing moves the order to REFUNDED.

## Local setup

Install JDK 21, Docker with Compose and PowerShell 7. Run commands from the repository root. Set JAVA_HOME to your JDK. The Maven Wrapper downloads Maven on first use. Reserve localhost ports 5432 and 8080.

1. In the Razorpay dashboard select Test Mode and generate a test key pair. Use a separate random local webhook secret if you skip webhook setup.
2. Start Docker Desktop. For repeat launches, optionally copy .env.example to .env once. Replace the placeholders locally. Use the existing database name, username and password if a volume already exists. Set POSTGRES_PASSWORD and DB_PASSWORD to the same value. The script accepts either password on its own. Use literal NAME=value lines without inline comments or shell commands. Process variables take precedence. Never commit this file.
3. From PowerShell run the command below. Missing secrets are prompted privately. The script checks local settings, starts PostgreSQL without recreating the existing container, verifies a database login and launches Spring Boot. Open [localhost:8080](http://localhost:8080). The app seeds five dishes in an empty menu. The dev server uses the existing canteenpay Compose project even from another checkout. Run only one local app at a time.

```powershell
.\start-dev.ps1
```

For a configuration and database check without launching Spring Boot use `.\start-dev.ps1 -CheckOnly`. The script restores the caller’s environment when it exits. It does not validate credentials through a live payment API.

4. For an admin demo, register a separate account and replace the example email below with its normalized email. Run in a second terminal, then sign out and back in.

```powershell
docker exec canteenpay-postgres psql -U canteenpay_user -d canteenpay -c "UPDATE users SET role = 'ADMIN' WHERE email = 'staff@example.invalid';"
```

Stop the app with Ctrl+C. Run `docker stop canteenpay-postgres` only if no other local app uses it to retain the database volume.

## Verification

Use a fresh PowerShell session without active datasource overrides. The tests use disposable data and create-drop schema management. **Never point tests at a development or shared database.**

```powershell
.\mvnw.cmd clean verify
# With the Compose database running and healthy
pwsh -NoProfile -File scripts/test-postgres.ps1
```

The first command uses in-memory H2 in PostgreSQL compatibility mode. The second creates a unique test database in the Compose container and drops it on exit. The database role must be able to create databases. On Linux use `sh ./mvnw clean verify` for H2.

| Local release check | Result |
| --- | --- |
| JDK 21 clean build and H2 | 117 passed, zero errors, failures or skips |
| PostgreSQL 16.16 | Same 117 tests passed, zero errors, failures or skips |
| Chrome with synthetic accounts | Registration, login, order placement, student 403 and admin 200 passed |

The [CI workflow](.github/workflows/verify.yml) runs both suites on public repository pushes and pull requests with a disposable PostgreSQL service. Tests use a fake gateway and local signature fixtures. SDK initialization needs no provider traffic.

**Historical hosted evidence** — Razorpay Test Mode Checkout, full refund processing and authenticated payment recovery were verified in earlier runs. They were not repeated for this source snapshot. Neither the simulated events nor the recovery result establish genuine webhook delivery.

## Screenshots

These captures use synthetic accounts with account and order fields masked.

| Order details | Admin dashboard |
| --- | --- |
| ![Order](docs/screenshots/desktop-order.png) | ![Admin](docs/screenshots/admin-dashboard.png) |
| **Mobile menu** | **Student access denied** |
| ![Mobile](docs/screenshots/mobile-menu.png) | ![Forbidden](docs/screenshots/access-denied-403.png) |

## Known limitations

This is a Test Mode portfolio application. Use synthetic demo accounts only. The [dependency assessment](docs/DEPENDENCIES.md) records unresolved Spring version matches. There is no login throttling, automatic expiry of abandoned orders or application-managed TLS termination. Hibernate updates the schema directly. Payment initiation holds a database lock during an external call. Future work includes a supported Spring release line, migrations, rate limits and monitoring for unresolved payments.

See [third-party notices and artwork credits](docs/ATTRIBUTION.md).
