# Simpbook

Simpbook is a voice-first, offline-capable digital **Bahi Khata** ledger application designed for Indian Kirana stores and small merchants, with multilingual support across **English**, **Hindi (हिंदी)**, and **Telugu (తెలుగు)**.

It combines a minimalist digital ruled ledger UI (built with Compose Multiplatform) with integer-safe paise accounting, an immutable audit trail, shopkeeper PIN security, and local Room persistence.

---

## Current Implemented Features

- **Digital Ruled Customer & Supplier Ledgers**
  - Dedicated ruled ledger pages per customer or supplier with permanent page numbers, account type, opening balance, and outstanding net balance.
  - Reverse-chronological transaction display (newest entries on top) with compact single-line rows that expand to reveal itemized breakdowns and voice transcripts.
  - Persistent in-ledger search and a Bahi Khata index drawer for fast page navigation.
- **Integer-Safe Financial Domain (`:core:domain`)**
  - All monetary math is computed exclusively in integer **paise** (`Long`) via `FinancialCalculator` to avoid floating-point rounding drift.
  - Supports customer udhaar/payments and supplier purchases/payments with immutable correction accounting.
- **Immutable Accounting Audit Trail**
  - Recorded entries are never destructively deleted; corrections create linked adjustment/reversal records with mandatory reasons and full audit history logs.
- **Voice-First Transaction Entry**
  - Android speech recognition (`SpeechRecognizer`) and spoken feedback (`TextToSpeech`).
  - Uses **Firebase AI Logic (Gemini)** with **Firebase App Check** for multilingual natural-language parsing, paired with a deterministic offline parser fallback (`OfflineVoiceCommandParser`).
  - Always requires explicit merchant review and confirmation before writing any transaction to the ledger.
- **Shopkeeper PIN Security**
  - PBKDF2-HMAC-SHA256 key derivation (`Pbkdf2PinKeyDerivation`) with Android Keystore AES-GCM secret wrapping (`AndroidKeystoreSecretBox`) and brute-force lockout protection.
  - Encrypted PIN preferences (`simpbook_merchant_prefs.preferences_pb`) are explicitly excluded from Android cloud backup and device transfer (`backup_rules.xml`, `data_extraction_rules.xml`).
- **Safe Offline-First Room Persistence & Migrations**
  - Local Room SQLite database with explicit versioned migrations through Room schema version 3 (including the additive `v2 -> v3` sync metadata migration), zero destructive migration fallbacks, and committed Room schema snapshots (`app/schemas/`: `1.json`, `2.json`, `3.json`).
  - Fresh installations start genuinely empty with zero automatic demo-data seeding (a manual demo-data loader exists for debug builds only and is blocked in release builds and non-empty ledgers).
- **Truthful Offline-First Sync Queue & Authenticated Cloud Push (Phase 3B-2)**
  - Every local write creates a `PENDING` sync queue entry with a stable idempotency key and deterministic state-machine transitions (`SyncStateMachine`).
  - Records are never falsely marked `SYNCED` upon local save; they remain `PENDING` or transition to retryable `FAILED` / `CONFLICT` until a configured remote backend returns a verified acknowledgement.
  - Authenticated push synchronization validates server acknowledgements/receipts, applies bounded retry/backoff for transient failures, quarantines permanent conflicts safely, and integrates with local Room persistence via `CloudSyncFactory` (falling back safely to offline-only `UnconfiguredRemoteSyncGateway` when Supabase credentials are not configured).
- **Cloud Pull, Reconciliation & Conflict Protection (Phase 3B-3)**
  - Authenticated incremental cloud pull retrieves remote updates using persisted cursor watermarks and applies snapshots transactionally through `PullSnapshotApplier`.
  - Preserves unacknowledged local writes, reconciles eligible quarantined conflicts against authoritative server state, and blocks misleading `SYNCED` status whenever sync is blocked or incomplete.
- **Cloud Authentication UI & Merchant Ownership Protection (Phase 3B-4)**
  - Dedicated Compose Multiplatform Email OTP sign-in and account-management UI (`CloudAuthOverlay` and `CloudAccountSettingsSection`) integrated into Settings, with **English**, **Hindi (हिंदी)**, and **Telugu (తెలుగు)** localization (`CloudAuthStrings`) and full **Light** and **Dark** theme support (`SimpbookTheme`).
  - Enforces explicit user confirmation before first-time binding of a local ledger to a cloud merchant account.
  - Persists session tokens exclusively through Android Keystore AES-GCM encrypted storage (`EncryptedCloudSessionStore`), with `simpbook_cloud_session.preferences_pb` excluded from Android cloud backup and device transfer (`backup_rules.xml`, `data_extraction_rules.xml`).
  - Provides safe sign-out (cancelling in-flight sync/auth operations and clearing local tokens while preserving `linkedMerchantId` and all local Room ledger data) and strict merchant-mismatch protection that blocks push/pull whenever the signed-in account does not match the bound ledger.
  - Classifies Supabase PostgREST and GoTrue v2 auth errors deterministically (`SupabasePostgrestErrorParser`), prioritizing semantic `error_code` values over numeric HTTP status codes so OTP and session failures surface accurate localized feedback.

---

## Technology Stack

- **Language:** Kotlin `2.4.21` (Kotlin Multiplatform)
- **UI:** Compose Multiplatform `1.11.0`, Material 3, Jetpack Compose BOM `2024.09.00`
- **Build System:** Gradle `9.3.1`, Android Gradle Plugin `9.1.1`, KSP `2.3.14`
- **Persistence:** AndroidX Room `2.7.0`, AndroidX DataStore Preferences `1.1.7`, SQLite Bundled JVM `2.5.0` (migration tests)
- **Concurrency & Serialization:** Kotlinx Coroutines `1.10.2`, Kotlinx Serialization JSON `1.8.0`
- **AI & Attestation:** Firebase BOM `35.1.0`, Firebase AI Logic (`firebase-ai`), Firebase App Check (reCAPTCHA / Debug provider)
- **Testing:** JUnit 4, Kotlin Test, Kotlinx Coroutines Test, Bundled SQLite JVM tests, Robolectric `4.16.1`

---

## KMP Module Architecture

Simpbook follows an Android-first Kotlin Multiplatform architecture:

```text
Simpbook/
├── app/                     # Android application entry point, Room DB/migrations, PIN security,
│                            # Android Speech/TTS, Firebase AI Logic & App Check, ViewModel
│   ├── schemas/             # Exported Room schema snapshots (1.json, 2.json, 3.json)
│   └── src/
│       ├── main/            # Android app source & resources
│       ├── test/            # JVM unit, security, migration, sync, seeding & lifecycle tests
│       └── androidTest/     # Android instrumentation smoke test
├── composeApp/              # Shared Compose Multiplatform UI (digital ruled ledger, overlays, Cloud Auth UI, design tokens)
│   └── src/
│       ├── commonMain/      # Shared UI screens, components, theme, item parser, multilingual strings
│       ├── commonTest/      # Shared UI & localization tests
│       └── iosMain/         # Initial iOS UIViewController bridge shell
├── core/
│   ├── common/              # Shared cross-module utilities (KMP)
│   ├── domain/              # Pure KMP financial calculator, ledger models, PIN & sync contracts, offline parser
│   └── data/                # KMP sync & Supabase client layer (GoTrue v2 auth, push/pull RPCs, error classification)
├── gradle/                  # Version catalog (libs.versions.toml) and Gradle wrapper
├── gradlew / gradlew.bat    # Unix and Windows Gradle wrapper scripts
├── supabase/
│   ├── migrations/          # Versioned PostgreSQL + RLS + SECURITY INVOKER RPC migrations
│   └── verification/        # Transactional SQL security & RLS verification scripts
├── .env.example             # Placeholder environment variables (Supabase sync; no GEMINI_API_KEY needed)
└── settings.gradle.kts      # Multi-module Gradle configuration
```

---

## Prerequisites & Android Setup

### Prerequisites
- **JDK:** 17 or 21 (AGP 9.x requires JDK 17+; verified on JDK 21)
- **Android SDK:** Compile & Target SDK `36` (`minSdk = 24`)
- **IDE:** Android Studio (latest stable supporting AGP 9.1+ and KMP)

### 1. Local Debug Keystore Setup (Fresh Clone)
For environment compatibility, `app/build.gradle.kts` configures `debugConfig` to use `${rootDir}/debug.keystore`, which is intentionally excluded from Git via `.gitignore` so no signing keys are ever committed.

After cloning the repository, create or copy a local debug keystore at the project root before building the debug APK:

- **Option A — Reuse your existing Android debug keystore (macOS / Linux):**
  ```bash
  cp ~/.android/debug.keystore ./debug.keystore
  ```
- **Option B — Generate a fresh local debug keystore (macOS / Linux / Windows):**
  ```bash
  keytool -genkey -v -keystore debug.keystore \
    -storepass android -alias androiddebugkey -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
  ```

> **Note:** Never commit `debug.keystore`, `*.keystore`, `*.keystore.base64`, or `*.jks` files. Release signing reads `KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD` from environment variables.

### 2. Firebase Configuration (Optional for Offline Core / Required for Gemini Voice Parsing)
Simpbook runs fully offline for ledger accounts, manual entry, search, PIN lock, and deterministic offline voice parsing. To enable **Firebase AI Logic (Gemini)** voice interpretation:

1. Create or open a Firebase project in the [Firebase Console](https://console.firebase.google.com/) and enable **Firebase AI Logic** and **Firebase App Check**.
2. Register an Android app with application ID `com.aistudio.simpbook.khatax` (matching `app/build.gradle.kts`) and register your debug/release SHA-1 / SHA-256 certificate fingerprints.
3. Download your `google-services.json` from Firebase Console and place it at:
   ```text
   app/google-services.json
   ```
   A sanitized structure reference is provided in `app/google-services.example.json`. `app/google-services.json` is listed in `.gitignore` so live project configurations are never committed.
4. For release builds using App Check reCAPTCHA attestation, update `recaptcha_site_key` in `app/src/main/res/values/firebase_applet_config.xml` with your project's public reCAPTCHA site key.
5. For debug builds with App Check enforcement enabled, register your debug token in Firebase Console or pass it via the `FIREBASE_APPCHECK_DEBUG_TOKEN` launch Intent extra.
6. No `GEMINI_API_KEY` is required in `.env` (Gemini requests are authenticated via Firebase AI Logic + App Check).

> **Build resilience:** Both `gradle.properties` (`googleServices.missing.passthrough=true`) and `app/build.gradle.kts` (`MissingGoogleServicesStrategy.WARN`) allow local compilation and unit tests to succeed even when `app/google-services.json` is not yet present.

### 3. Supabase Cloud Sync Setup (Optional — Offline-First by Default)
Offline local ledger operations never require a Supabase account or network connectivity. When you want to enable optional cloud backup and multi-device sync using a dedicated Supabase project:

1. **Create a Dedicated Supabase Project**
   - Create a dedicated Supabase project for Simpbook (recommended region: **Mumbai / `ap-south-1`** for Indian Kirana merchants).
2. **Configure Email OTP Authentication**
   - In **Supabase Dashboard → Authentication → Providers → Email**, enable Email OTP sign-in.
   - In **Authentication → Email Templates**, ensure the sign-in template renders `{{ .Token }}` (6-digit OTP code) for frictionless mobile entry without deep-link magic links.
3. **Apply the Versioned SQL Migration**
   - Open **Supabase Dashboard → SQL Editor** (or use Supabase CLI) and execute:
     ```text
     supabase/migrations/20261205000100_simpbook_cloud_sync.sql
     ```
   - This creates the non-exposed `ledger` schema (`merchants`, `ledger_accounts`, `ledger_transactions`, `audit_logs`), `FORCE ROW LEVEL SECURITY` policies, immutability/deferred-pair triggers, and nine validated `public.rpc_*` (`SECURITY INVOKER`) functions.
4. **CRITICAL — Keep `ledger` Out of PostgREST Exposed Schemas**
   - Go to **Supabase Dashboard → Project Settings → Data API → Exposed Schemas**.
   - Verify that **`ledger` is NOT listed** in Exposed Schemas (keep only `public` exposed, or `public` plus `graphql_public` if unused).
   - **Why this matters:** Base financial tables live in `ledger` while all client calls go through the nine validated `SECURITY INVOKER` RPCs in `public`. Keeping `ledger` unexposed prevents PostgREST from auto-generating direct REST endpoints (`/rest/v1/merchants`, `/rest/v1/ledger_transactions`, etc.), closing direct table-write bypass vectors while still enforcing `FORCE ROW LEVEL SECURITY` inside every RPC.
5. **Run the Security & RLS Verification Script**
   - In **Supabase Dashboard → SQL Editor**, execute:
     ```text
     supabase/verification/001_verify_rls_and_security.sql
     ```
   - The script runs inside `BEGIN; ... ROLLBACK;` so no test users or rows are left behind. Confirm it prints:
     `ALL SIMPBOOK PHASE 3A SECURITY & RLS CHECKS PASSED (18/18 groups)`.
6. **Configure Client Placeholders (No Secrets in Git)**
   - In an untracked local `.env` file copied from `.env.example` (or your CI/CD secrets store), set:
     - `SUPABASE_URL` (your project URL, e.g., `https://<project-ref>.supabase.co`)
     - `SUPABASE_PUBLISHABLE_KEY` (your project's public publishable / anon key)
   - **Never** place the Supabase `service_role` / secret key in `.env`, `.env.example`, or Android client code.

> **Runtime behavior:** When `SUPABASE_URL` and `SUPABASE_PUBLISHABLE_KEY` are configured in the build environment, `CloudSyncFactory` wires the Phase 3B-1/3B-2/3B-3/3B-4 cloud auth, push, and pull stack into `MainActivity` and `SimpbookViewModel` for user-triggered manual sync. When unconfigured, the app falls back to `UnconfiguredRemoteSyncGateway` and operates fully offline with all local writes safely queued in Room.

---

## Build & Test Commands

### Build Android Debug APK
- **macOS / Linux:**
  ```bash
  ./gradlew :app:assembleDebug
  ```
- **Windows:**
  ```bat
  gradlew.bat :app:assembleDebug
  ```

### Run Unit, Migration, Security, Sync & Lifecycle Tests
- **macOS / Linux:**
  ```bash
  ./gradlew :core:domain:testAndroidHostTest \
    :core:data:testAndroidHostTest \
    :composeApp:testAndroidHostTest \
    :app:testDebugUnitTest
  ```
- **Windows:**
  ```bat
  gradlew.bat :core:domain:testAndroidHostTest :core:data:testAndroidHostTest :composeApp:testAndroidHostTest :app:testDebugUnitTest
  ```

---

## Current Limitations

- **Manual Cloud Sync Only:** Cloud push and pull synchronization are explicitly user-triggered from the Sync UI; automatic background scheduling (e.g., WorkManager periodic sync) is not yet implemented.
- **Android-First Delivery (iOS Bindings Pending):** Shared UI (`:composeApp`), financial domain (`:core:domain`), and sync clients (`:core:data`) compile as Kotlin Multiplatform modules, while iOS-specific storage, speech, and Keychain bindings are not yet implemented (`MainViewController.kt` is currently a UI entry shell).
- **Legacy Files Temporarily Retained:** Pre-redesign UI/domain compatibility files in `:app` are intentionally retained during the incremental migration and will be cleaned up in a dedicated cleanup milestone.
- **Robolectric Offline/Rate-Limit Sensitivity:** Robolectric tests download Android framework jars from Maven Central on first run; in restricted or rate-limited CI/container environments, ensure the Robolectric SDK jar is pre-cached locally.
