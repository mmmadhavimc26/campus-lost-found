# Campus Lost and Found

A Spring Boot application for reporting lost and found items on campus. The frontend uses plain HTML, CSS and JavaScript served directly by the backend.

## Working features

- Student Google sign-in restricted to verified `@mc.vjti.ac.in` Google Workspace accounts. First sign-in creates an account; returning students keep their reports and claims.
- Local demo login with Mayank and Test accounts. Production disables shared demo sign-in.
- Admin password sign-in with authenticator setup, a six-digit code and ten single-use backup codes.
- Additional admin account creation from the admin account page, confirmed with the current admin's password and a fresh authenticator code.
- Public noticeboard with report type, category, subtype and keyword search filters (latest 200 reports).
- Lost and found report creation with a validated 37-subtype taxonomy.
- Report management: students can edit their own open reports (if no claims have been submitted) or remove them with confirmation via soft-deletion (`CANCELLED`).
- Typo-tolerant ranked matching (Matching Engine V2) with strict textual evidence gating.
- Duplicate report warnings that retain both reports.
- Private text ownership evidence with one claim per student per found report.
- Admin report and claim review with recorded reasons, competing claims, custody history and confirmed physical handovers.
- Student-visible decisions, collection locations and recovery status.
- Flyway database migrations (V1 through V6), automated test suites and Docker container configuration.

## Current status and planned work

Implemented in this milestone:
- New reports appear immediately with OPEN status and PENDING staff review. Admins can approve them or reject and remove them from the public noticeboard.
- Claims progress from PENDING to APPROVED or REJECTED. Confirmed physical handover marks the approved claim HANDED_OVER and the found report RECOVERED.
- Public noticeboard entries show general descriptions, categories, subtypes, campus zones and dates. Identifying details (serial numbers, hidden contents) are withheld from public view and stored only in private claims.
- Google account IDs identify students across sign-ins. Email addresses and authentication details stay out of public reports.

Planned for future milestones:
- Optional private supporting-evidence uploads.
- Notifications and collection appointments.
- TF-IDF/cosine-similarity evaluation and reporting-pattern analytics.

## Technology

Java 17, Spring Boot 3.5.16, Spring MVC, Data JPA, Spring Security, Maven and Flyway. Production uses PostgreSQL (Supabase or Render); local development and testing use file-backed or in-memory H2 in PostgreSQL compatibility mode. The frontend uses standard browser APIs without external JavaScript frameworks.

## Local setup and execution

Install JDK 17 and ensure `JAVA_HOME` is set.

Windows PowerShell:

```powershell
.\mvnw.cmd spring-boot:run
```

macOS/Linux:

```sh
sh ./mvnw spring-boot:run
```

Open http://localhost:8080 and select **Sign in**. Local development offers Mayank and Test sample accounts. Google sign-in appears when `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET` are configured. Three fictional demo reports are inserted when starting with an empty database. Set `SEED_DEMO=false` to start with a blank noticeboard. Local records persist under `data/`, which is excluded from Git.

Run tests:

```powershell
# Backend test suite (Maven / JUnit 5)
.\mvnw.cmd test

# Frontend test suites (Node.js 18+)
node --test src/test/js/*.test.cjs
```

Build executable JAR:

```powershell
.\mvnw.cmd clean package
java -jar target/lost-found-0.1.0.jar
```

## Demo accounts

Two fixed demo students are provided:
- **Mayank** (`mayank`, display: `Mayank (demo student)`)
- **Test** (`bob`, display: `Test (demo student)`)

Anyone using a local demo profile accesses the same sample student's records. Use fictional details with these profiles. Production sets `app.demo-login-enabled=false` and blocks both demo login endpoints. Historical accounts and their report associations remain in the database.

## Student Google sign-in

Create a Google OAuth client with application type **Web application**. Register both callback URLs:

```text
http://localhost:8080/login/oauth2/code/google
https://campus-lost-found-7pw0.onrender.com/login/oauth2/code/google
```

Set `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET` in the server environment. The client secret stays on the backend. For local Google sign-in, set these variables in the same terminal before launching the app.

Spring Security validates Google's ID token, OAuth state and OpenID Connect nonce. The backend requires a verified email ending in exactly `@mc.vjti.ac.in` and a Google Workspace `hd` claim equal to `mc.vjti.ac.in`. Personal accounts and other domains are rejected. New accounts receive the STUDENT role.

The Google subject ID is stored uniquely in `app_users.google_subject`. Repeated and simultaneous sign-ins reuse the same account. An email collision with an existing account is rejected. Disabled students cannot sign in or continue using authenticated APIs. Students can sign out through the normal CSRF-protected logout endpoint.

An interrupted report or claim form is temporarily saved in the tab's session storage when Google sign-in starts. It is restored only when the same student returns and removed from storage after restoration or sign-out.

## Admin sign-in and authenticator

Set these server environment variables to provision the first administrator:

| Variable | Value |
| --- | --- |
| `ADMIN_EMAIL` | The administrator's email address |
| `ADMIN_INITIAL_PASSWORD` | A new password with at least 12 characters and at most 72 UTF-8 bytes |
| `ADMIN_MFA_KEY` | A Base64-encoded encryption key generated from 32 random bytes |

Generate the encryption key locally:

```sh
node -e "console.log(require('node:crypto').randomBytes(32).toString('base64'))"
```

Store the key in the server environment and retain it across deployments. It encrypts the authenticator secret in PostgreSQL. The password is stored as a BCrypt hash when the admin account is first created. Existing student accounts retain the STUDENT role. Reusing a student's email for bootstrap fails without changing that account.

Deploy, open **Sign in → Admin sign-in**, and enter the configured admin email and password. On first sign-in, scan the QR code with Google Authenticator or Microsoft Authenticator. Manual time-based setup is also available. Enter the six-digit code, then download or save the ten backup codes. Each backup code can replace the authenticator code once. After setup, sign-in requires the password followed by an authenticator or unused backup code.

The password step creates a five-minute sign-in challenge. ADMIN access is granted after the second factor succeeds. Authenticator codes cannot be reused. Password and second-factor failures share a counter that locks the account for 15 minutes after five unsuccessful attempts. Backup code consumption and authenticator activation are serialized with a database row lock.

After confirming admin sign-in, remove `ADMIN_INITIAL_PASSWORD` from Render. Keep `ADMIN_EMAIL` and `ADMIN_MFA_KEY`. Restarts preserve the existing password, authenticator and backup-code usage. Changing the initial password variable does not reset an existing account.

The admin account page shows authenticator status, remaining backup codes and report/claim review lists.

To add another administrator, sign in as an admin and expand **Add administrator** on the admin account page. Enter the new admin's name, email and initial password, then confirm with your own password and a fresh authenticator code. The new admin signs in through the same admin page and connects their own authenticator. Their password, authenticator secret and backup codes are separate records. Existing student accounts cannot be overwritten or promoted through this form.

Every fully authenticated admin can create additional admins after confirming their password and authenticator. `ADMIN_EMAIL` provisions the first account during setup. Additional admins sign in using their own database-backed accounts.

The report page checks the current session before loading report settings. Its header shows **Checking account** until the check completes, identifies an authenticated admin, and offers a retry when the check fails.

## Report review, claims and collection

Students' reports appear immediately so they can find matches while staff review the posts. The admin **Reports** list offers awaiting-review, open, rejected, recovered, cancelled and all-report filters. Each decision records a reason, the reviewing admin and the time. Rejected reports leave the public noticeboard and remain available to their owner with the decision reason. Existing reports remain visible when migration V6 is applied.

The **Claims** list separates pending, approved, rejected and handed-over claims. Open a found item to compare its competing claims and private identifying details. Both approval and rejection require a reason that the claimant sees in **My claims**. One claim can be approved for an item at a time. Approval reserves collection while the report stays OPEN. An admin can revoke approval with a reason before handover and review another claim.

Staff can record receiving an item and subsequent storage transfers. Custody updates record location, note, staff member and timestamp. Approved claimants see the collection location. Public reports and other students' claim views do not expose private identifying details or decision reasons belonging to another student.

When claiming a found item, a student can link their own open lost report in the same category. After physical collection, the admin enters a collection note and explicitly confirms handover to the approved claimant. The system records one receipt, marks the claim HANDED_OVER, marks the found report and linked lost report RECOVERED, and rejects remaining pending claims on that found item with a reason. Other lost reports remain open.

All state changes lock the parent item record. Reviews also check the version displayed to the reviewer. Conflicting or stale decisions return HTTP 409. Unique receipt constraints prevent duplicate recovery records. Retrying a completed handover for the same claim returns its original receipt. A failed handover rolls back the operation.

### Review demonstration

Use fictional records in a local demo:

1. As admin, report a found backpack.
2. As Mayank, report a lost backpack and submit a claim linked to that lost report.
3. As Test, submit a competing claim with different identifying details.
4. As admin, open the found report and compare both claims.
5. Approve Mayank with an ownership-verification reason and reject the competing claim with its own reason.
6. Record the storage location. Check each student's claim view for the decision.
7. Confirm physical handover and verify that both linked reports become RECOVERED.

### Activity diagram

```mermaid
flowchart TD
    A[Submit lost or found report] --> B[Publish report and queue staff review]
    B --> C{Similar report found?}
    C -->|No| D[Keep report open]
    C -->|Yes| E[Submit private ownership claim]
    B --> F{Staff report review}
    F -->|Reject with reason| G[Remove report and reject pending claims]
    F -->|Approve| H[Keep report open]
    E --> I[Staff compare competing claims]
    I --> J{Ownership verified?}
    J -->|No| K[Reject claim and show reason to claimant]
    J -->|Yes| L[Approve one claimant for collection]
    L --> M[Record custody and storage updates]
    M --> N{Physical handover confirmed?}
    N -->|No| O[Keep reports open]
    N -->|Yes| P[Record one handover receipt]
    P --> Q[Recover found report and linked lost report]
    Q --> R[Close remaining pending claims on the found item]
```

## Matching Engine V2

When a student selects **Find matches** on a report, the backend evaluates candidate reports of the opposite type (`LOST` versus `FOUND`) in the same category. Candidates are evaluated symmetrically regardless of submission order.

### Eligibility rules
- Both reports must be `OPEN`.
- Reports must belong to opposite kinds (`LOST` vs `FOUND`) within the same category.
- Found date must be 0–14 calendar days after loss date.
- Incompatible specific subtypes are disqualified.

### Scoring components (0–100 points)
1. **Subtype (up to 35 points):**
   - 35 points: Both reports share the same specific subtype (e.g., `LAPTOP` to `LAPTOP`).
   - 20 points: Generic subtype fallback (`OTHER_*` or `MISC` matched with any subtype in the category).
   - 0 points & disqualified: Different specific subtypes within the same category (e.g., `LAPTOP` vs `SMARTPHONE`).
2. **Campus zone (up to 20 points):**
   - 20 points: Reports share the same named campus location.
   - 0 points: Different locations or `OTHER`.
3. **Date gap (up to 20 points):**
   - 20 points: 0–1 day gap between loss and found dates.
   - 12 points: 2–7 day gap.
   - 5 points: 8–14 day gap.
4. **Keyword similarity (up to 25 points):**
   - Tokenization: words lowercased, non-alphanumeric characters stripped, words under 3 characters and stopwords filtered.
   - Category-aware synonym canonicalization: maps domain synonyms within their category (e.g., `notebook` &rarr; `laptop` in ELECTRONICS; `flask` &rarr; `bottle` in OTHER; `diary` &rarr; `planner` in BOOKS).
   - Typo tolerance: Damerau-Levenshtein distance with adjacent transposition cost 1. Matched if similarity &ge; 0.80 and token length &ge; 4. Numeric and model codes require exact match.
   - Protected confusable words: blocks false-positive fuzzy matches between distinct words (e.g., `bottle`/`battle`, `white`/`write`, `metal`/`medal`, `chair`/`chain`).
   - Bipartite matching: genuine two-stage optimization (maximizes cardinality $K$ via augmenting paths first, then maximizes total similarity via min-cost flow with deterministic tie-breaking).
   - Jaccard similarity: $J = |M| / (|A| + |B| - |M|)$. Points: $\text{round}(J \times 25)$.

### Evidence gating
- **Zero Evidence Rule:** A report pair with zero matched keywords ($|M| = 0$) is immediately discarded (score 0), even if subtype, location and dates match.
- **Strong Match:** Score &ge; 75, $|M| \ge 2$, and $J \ge 0.30$.
- **Possible Match:** Score &ge; 50, $|M| \ge 1$, and $J \ge 0.10$ (capped at 74 if raw score &ge; 75 fails the Strong gate).
- **Weak Match:** Score &ge; 40, $|M| \ge 1$ (capped at 49 if raw score &ge; 50 fails the Possible gate).
- **Discarded:** Score < 40 or $|M| = 0$.

### Duplicate warnings
A report submission checks for potential duplicates with existing `OPEN` reports having the same kind, category, location, compatible subtypes, event date within 1 day, and either an identical case-insensitive title or description Jaccard similarity &ge; 0.50. The creation response returns warnings while retaining both reports.

## API

GET `/api/csrf` first, retain the session cookie and send the returned token using its `headerName` for write operations. Refresh the token after login or logout.

| Method | Path | Access | Description |
| --- | --- | --- | --- |
| GET | `/api/health` | Public | Process health check (`status: UP`) |
| GET | `/api/csrf` | Public | CSRF token and header name |
| GET | `/api/options` | Public | Categories, subtypes by category and locations |
| GET | `/api/auth/demo-accounts` | Public | Selectable demo students (Mayank and Test) |
| POST | `/api/auth/demo` | Public + CSRF | Sign in as demo student `{"account":"mayank"}` or `"bob"` |
| POST | `/api/auth/logout` | Session + CSRF | Sign out and end session |
| GET | `/api/me` | Student | Current signed-in student details |
| GET | `/api/reports` | Public | Public noticeboard (latest 200 reports) |
| GET | `/api/me/reports` | Student | Reports submitted by current user |
| POST | `/api/reports` | Student + CSRF | Create a lost or found report |
| PUT | `/api/reports/{id}` | Report owner + CSRF | Edit own open report without claims |
| DELETE | `/api/reports/{id}` | Report owner + CSRF | Soft-delete own open report (`CANCELLED`) |
| GET | `/api/reports/{id}/matches` | Report owner | Retrieve ranked potential matches |
| POST | `/api/reports/{id}/claims` | Student other than finder + CSRF | Submit private ownership claim |
| GET | `/api/me/claims` | Student | Claims submitted by current user |

Public report responses omit user identifiers and private claim details. Claims are stored as plain text and separated by account.

## Production deployment

### Architecture overview
The application runs as a Docker container on **Render** connected to a managed **Supabase PostgreSQL** database.

### Automated Flyway migrations
Database schema management is fully automated via Flyway on application bootstrap:
1. `V1__initial_schema.sql`: creates `app_users`, `reports`, `claims`, constraints and indexes.
2. `V2__rename_demo_student.sql`: updates demo account display names.
3. `V3__add_report_subtype.sql`: adds the `subtype` column idempotently (`ADD COLUMN IF NOT EXISTS`), backfills historical rows with category-specific generic fallbacks, enforces `NOT NULL`, and creates `idx_reports_matching_v2`.
4. `V4__add_google_identity.sql`: adds the unique, nullable Google subject ID to existing student records.
5. `V5__add_admin_authentication.sql`: adds roles, encrypted authenticator storage, failed-attempt tracking and hashed single-use backup codes.
6. `V6__add_review_and_handover.sql`: adds review reasons, reviewer records, version checks, linked lost reports, custody events and unique handover receipts. Historical reports retain their visibility and existing claims remain pending.

The V3 migration is idempotent: if the `subtype` column, constraints or indexes already exist in production, Flyway executes safely, preserves existing subtype values without overwriting them, and records version 3 in `flyway_schema_history`. Unexpected or null categories fail fast.

### Supabase database configuration
When connecting to Supabase:
- Use the **Supabase Shared Pooler in Session Mode** on port `5432` (`aws-0-ap-southeast-2.pooler.supabase.com:5432/postgres?sslmode=require`).
- Do **not** use transaction poolers on port `6543`; Flyway relies on session-level advisory locks (`pg_advisory_lock`), which fail in transaction poolers.
- The application connects directly using administrative JDBC credentials (`postgres`). In the Supabase Dashboard under **Project Settings &rarr; API**, disable the PostgREST and GraphQL Data APIs or remove `public` from exposed schemas so application tables are never exposed over public HTTP REST endpoints.

### Render environment variables
Configure the web service on Render with the following environment variables:

| Variable | Value | Description |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `prod` | Activates production profile |
| `DB_HOST` | `aws-0-ap-southeast-2.pooler.supabase.com` | Supabase pooler host |
| `DB_PORT` | `5432` | Session mode port |
| `DB_NAME` | `postgres` | Database name |
| `DB_USER` | `postgres.<project-ref>` | Database user (required) |
| `DB_PASSWORD` | `<secret>` | Database password (required secret) |
| `DB_PARAMS` | `?sslmode=require` | Enforces SSL encryption in transit |
| `SEED_DEMO` | `false` | Set `false` in production; `true` seeds sample reports |
| `GOOGLE_CLIENT_ID` | OAuth client ID | Enables student Google sign-in together with the secret |
| `GOOGLE_CLIENT_SECRET` | OAuth client secret | Required secret for Google sign-in |

Both `DB_USER` and `DB_PASSWORD` are strictly required in `application-prod.properties`; missing credentials fail fast at startup.

### Deploying updates
1. Commit and push repository changes to GitHub.
2. Render detects changes to `campus-lost-found/` and triggers a Docker build running `mvn clean verify`.
3. The container starts, executes Flyway migrations up to the current version, and begins serving requests.

## Session handling and background keep-awake

- In-memory sessions end upon container restart or redeployment. The frontend refreshes expired CSRF tokens automatically and prompts for sign-in if the session has lapsed. Google redirects preserve open form input for the same student.
- A GitHub Actions workflow (`.github/workflows/keep-site-awake.yml`) pings `/api/health` every 10 minutes (at minutes 03, 13, 23, 33, 43 and 53 UTC) to reduce free-tier container sleep. It performs up to six HTTP GET retries and never mutates data.
