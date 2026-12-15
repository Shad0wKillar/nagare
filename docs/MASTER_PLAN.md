# Nagare — Master Engineering & Product Plan

> **[SUPERSEDED — Archived Phase 1 Compose Plan]** The UI was rebuilt in Pure Java + Native Android Views in commit `a75186c` (`7de0add`), removing all Jetpack Compose code and dependencies. See `gitignored/plans/CURRENT_PLAN.md` (local) for the active Phase 2 roadmap and `gitignored/GUIDELINES.md` for mandatory engineering & 3-agent verification rules.

> **App Name:** Nagare (*流れ* — "flow")  
> **Repository:** `/home/shad0wkillar/dev/personal/nagare`  
> **Application ID:** `pk.nagare.app`  
> **Platform & Stack:** Native Android · Kotlin 2.2.21 · Jetpack Compose (Material 3) · Room 2.8.5 (SQLite) · WorkManager 2.10.5 · Pure Compose Canvas Charts · Manual DI (`AppContainer`)  
> **Target Device:** Realme C75 (Android 14 / Realme UI 5.0 · 6.72" FHD+ 90Hz · MediaTek Helio G92 Max · 6,000 mAh)  
> **Planning & Review Panel:** Gemini 4 Neon (`high`) · Claude Sonnet 5.5 (`medium`) · GPT-6.1 SOL (`medium`)

---

## 1. Competitive Audit & Feature Checklist

### 1.1 Existing Finance Apps Review

| App | Best Strengths | UX Pain Points | Adopted for Nagare |
|---|---|---|---|
| **Cashew** | Calm Material 3 tonal surfaces, clean pill filters, clear typography, privacy-first. | Slow manual entry for power users; no Pakistani SMS parser; hidden transfers/IOUs; heavy effects can drop frames on mid-range GPUs. | Calm tonal surface layering, pill filters, crisp visual hierarchy — tuned for 90Hz frame stability. |
| **Ivy Wallet** | Instant keypad-first entry, dark-first aesthetic, clean Income/Expense/Transfer model. | Home clutter with >5 accounts; no running balance or bank reconciliation; limited analytics drill-down. | Immediate custom-keypad entry and dark-first aesthetic, paired with compact account pills and full auditability. |
| **Bluecoins** | Exact decimal rigor, running balances, balance reconciliation, CSV/PDF reports, SMS capture. | Crowded Material 2 density; steep cognitive load; tedious multi-screen editing just to add a note to an auto-captured SMS. | Exact paisa accounting, reconciliation, and statement rigor wrapped in effortless modern UX. |
| **Wallet (BudgetBakers)** | Polished multi-account overview and period-over-period cashflow framing. | Upsell/sync clutter; painful renaming/transfer conversion on bank-imported entries. | Clear Week/Month/Year cashflow cards — 100% local-first and instant. |
| **Money Manager (Realbyte)** | Fast daily entry, daily grouped ledger headers with subtotals, strict double-entry transfers. | Dated UI, small touch targets, zero SMS auto-capture, awkward dummy accounts for IOUs. | Daily grouped ledger headers and true double-entry transfers, modernized with `>=48dp` hit targets and native People/IOUs. |
| **Fold / Axio** | South Asian SMS parsing, SMS bank-balance extraction, "needs review" tagging. | Cloud lock-in, India-centric rules, promo/loan clutter, awkward pure-cash + P2P split flows. | Offline-first Pakistani SMS parsing + SMS balance reconciliation + frictionless "Needs Note" triage. |

### 1.2 Four Pakistan-Specific UX Problems Solved by Nagare
1. **Cryptic Bank/JazzCash SMS:** Bank alerts show exact PKR + balance, never *why* you spent it → **Home "Needs Note" Banner + Inline `+ Note` editing in Ledger + SMS Review Queue**.
2. **Double-Counted Transfers & ATM Withdrawals:** Moving Rs. 10,000 Bank → JazzCash or ATM Bank → Cash inflates income/expenses → **True Double-Entry Transfers** (principal neutral, ATM/IBFT/WHT fees booked separately to Bank Fees).
3. **Informal Friend Splits ("Bhai JazzCash bhej dena"):** Paying cash/JazzCash for friends corrupts spending stats → **Native People & IOU Ledger** with partial/full 1-tap Settlement tied directly to real accounts.
4. **Silent Balance Drift:** Unlogged cash or tiny WHT/SMS fees make balances drift from bank reality → **SMS Balance Reconciliation Badge** showing exact `Δ` vs last bank SMS balance with 1-tap Reconcile.

### 1.3 Prioritized Feature Checklist
- **P0 (Included in Phase 1 Build):**
  - Exact integer paisa double-entry ledger (`Long`, zero floating point)
  - 4-tab navigation (**Home · Ledger · Insights · Vault**) + persistent Quick-Add FAB
  - Sub-5-second Quick-Add Bottom Sheet (custom keypad, `00` key, inline math `850+400`, zero IME jump, Outflow/Inflow/Transfer/IOU)
  - Offline Pakistani SMS + optional Notification auto-capture (JazzCash English/Urdu/Roman-Urdu, EasyPaisa, Meezan, HBL, UBL, Alfalah, MCB, ABL, Askari, SCB, Faysal, Bank Islami, SadaPay, NayaPay)
  - Strict OTP/promo/failed-transaction filtering + conservative multi-layer deduplication
  - In-app **SMS Capture Hub**: `Review` (Needs Note queue), `Rules` (bank/keyword auto-tagger), `Simulator` (paste & test any SMS live), and Historical Inbox Backfill Importer (dry-run preview)
  - Full filterable **Ledger (Statements)** with sticky daily headers, optional running balance, inline `+ Note` editing, swipe gestures with 4s Undo snackbar, and UTF-8 CSV export
  - Interactive **Insights (Charts)** (Week/Month/Year paired cashflow bars + net trend line with touch scrub, interactive category donut with tap-to-drill-down, account distribution, top merchants/people, savings rate)
  - **Vault (Accounts + People/IOUs)** with SMS balance reconciliation, Transfer+Fee flow, and partial/full IOU settlements
  - Dark-first + Light Material 3 theme, mandatory `tnum` tabular numerals, 1-tap Privacy Mode (`Rs. •••••`), Local JSON Backup/Restore, and future **Cloud Sync** & **Voice Quick-Add** extension seams + Settings roadmap entries.

---

## 2. Information Architecture & Design System

### 2.1 Navigation & Chrome
- **Bottom Bar (4 Tabs, 72dp):**
  1. **Home** — Hero total liquid PKR, horizontal Account Pills (with reconciliation dots), Week/Month/Year Flow Card, conditional Amber "Needs Note" SMS banner, recent transactions.
  2. **Ledger** — Sticky search + multi-filter chip rail (`Date`, `Account`, `Type`, `Category`, `Person`, `Needs Note`), live filtered summary strip, chronological sticky daily headers, running balance toggle, inline `+ Note` expansion, swipe-to-note / swipe-to-delete (4s Undo), CSV export.
  3. **Insights** — Period & account scope selector, Savings Rate & Daily Avg KPIs, pure Compose Canvas Cashflow Bar/Net Line chart (touch scrub + haptics), interactive Category Donut (tap-to-drill-down to filtered Ledger), Account Balance split bar, Top Merchants & People.
  4. **Vault** — Top segmented switch (`Accounts` | `People & IOUs`): grouped Account cards with SMS Reconciliation badge & Transfer CTA; People list with "Owed to You / You Owe" summary & 1-tap Settle Up.
- **Persistent Quick-Add FAB:** Bottom-right thumb zone (long-press opens Quick Transfer).
- **Top Bar Utilities:** Privacy Eye toggle (`Rs. •••••`), SMS Capture Hub button (with amber count badge), Settings gear.

### 2.2 Visual Tokens & 90Hz Snappiness Rules
- **Brand:** Deep ink/slate surfaces (Dark default: `#0B0F14` canvas, `#121821` cards, `#19222E` elevated, `#243040` 1dp hairlines; Light: `#F6F8FA` canvas, `#FFFFFF` cards).
- **Semantic Colors:** Emerald Inflow (`#34D399`/`#059669`), Coral Outflow (`#FB7185`/`#E11D48`), Indigo Transfer (`#818CF8`/`#4F46E5`), Amber Needs-Note/Drift (`#FBBF24`/`#D97706`), Teal IOU Receivable, Violet IOU Payable.
- **Typography:** Clean geometric sans with mandatory `fontFeatureSettings = "tnum"` in a dedicated `NagareMoneyText` composable. Non-breaking `Rs.\u00A0` prefix, sign before `Rs.` (`-Rs. 1,250.50`), dimmed `.00` paisa, auto-scale down on huge amounts (never ellipsize money).
- **90Hz Realme C75 Rules:** Zero `Modifier.blur()` or heavy shadows in scrolling lists; `@Immutable` UI models; zero formatting/regex inside `@Composable`; stable `key` + `contentType` on all `LazyColumn`/`LazyRow`; `>=48dp` interactive hit targets; tactile haptics (`KEYBOARD_TAP`, `CLOCK_TICK`, `CONFIRM`, `REJECT`).

---

## 3. Technical Architecture & Exact Double-Entry Ledger

### 3.1 Gradle Module Structure
```text
/home/shad0wkillar/dev/personal/nagare/
  app/                 Android Compose UI, AppContainer DI, Navigation, Platform SMS/Notif/WorkManager
    .../feature/home/
    .../feature/ledger/
    .../feature/insights/
    .../feature/vault/
    .../feature/entry/
    .../feature/capture/
    .../feature/settings/
  core/
    model/             Pure JVM: Money (Long paisa), ULID IdGenerator, enums, date buckets (Asia/Karachi)
    ledger/            Pure JVM: Balanced double-entry posting engine, commands, invariants
    sms/               Pure JVM: Normalizer, noise filters, Pakistani rule packs, conservative dedup, 40+ tests
    sync/              Pure JVM: SyncGateway interface, LocalOnlySyncGateway, versioned sync DTOs
    voice/             Pure JVM: VoiceCapturePort & PendingVoiceJob contracts (Phase 2 ready)
    database/          Android: Room v1 schema, SQLite triggers, DAOs, atomic repositories
```

### 3.2 Exact Money & Double-Entry Posting Invariants
- **Integer Paisa Only:** `Money(currencyCode = "PKR", amountPaisa: Long)` — parsed via exact string/BigDecimal math, checked overflow, SQLite `SUM()` only (never `Float`/`Double`/`TOTAL()`).
- **Signed Postings (`PostingEntity`):** Positive = Debit, Negative = Credit. Every `POSTED` journal MUST sum to `0` within its currency (enforced both in Kotlin and via SQLite triggers!).
  - **Income:** Debit Account `A`, Credit Income `A`.
  - **Expense:** Debit Expense `A` + Debit Fees `F`, Credit Account `A + F`.
  - **Transfer / ATM Withdrawal:** Debit Dest Account (e.g., Cash/JazzCash) `A` + Debit Fees `F`, Credit Source Bank `A + F` (principal is neutral; only `F` counts as spending).
  - **IOU Given / Received / Settlement:** Tracked via Person Receivable/Payable ledger accounts + `IouAllocationEntity` so partial/full settlements never inflate spending or income.
- **Room Schema v1 Tables:** `ledger_accounts`, `accounts`, `account_balance_observations`, `categories`, `people`, `transactions`, `postings`, `iou_allocations`, `transaction_revisions`, `sms_rules`, `raw_captured_events`, `captured_event_transaction_links`, `sync_outbox`, `pending_voice_jobs`.
- **Future Extensibility Baked Into Schema v1:**
  - Every ledger mutation atomically writes a versioned `sync_outbox` record (`WAITING_FOR_GATEWAY` under `LocalOnlySyncGateway`), ready for future `CloudflareWorkerSyncGateway` or `VpsSyncGateway` via `WorkManager`.
  - `pending_voice_jobs` table and `VoiceCapturePort` interface reserved in schema v1 (no mic permission or ONNX bloat shipped in Phase 1).

---

## 4. Pakistani SMS & Notification Parsing Engine

- **Unified Pipeline:** `SmsReceiver` (`RECEIVE_SMS`, `goAsync()` -> save raw -> `WorkManager`) + opt-in `NotificationListenerService` (for SadaPay/NayaPay/bank pushes) + lazy `READ_SMS` Historical Backfill Scanner → all feed `Normalizer` (Urdu/Arabic-Indic digit conversion, `Rs.`/`PKR` normalization) → `NoiseFilter` → `SenderResolver` → `RuleEngine` (User rules > Built-in PackV1 > Generic fallback) → `Deduplicator` → `LedgerCommandService`.
- **Strict Noise Filtering:** Rejects OTP/MPIN/PIN/CVV, declined/failed/insufficient-balance alerts, balance-only replies, login alerts, and marketing promos (recording exact `rejectReason` for Simulator transparency).
- **Conservative Multi-Layer Deduplication:**
  1. Raw SHA-256 hash (`normalizedBody + sender + minuteBucket`) prevents duplicate backfill imports.
  2. Scoped `(provider, txnRef)` (TID/RRN/STAN) prevents double-delivery.
  3. Cross-source fuzzy merge (`SMS` + `NOTIFICATION` within 120s for same account/direction/amount, ONLY across different sources — never merging two separate SMSes!).
- **Android 14 / Realme UI 5.0 Reliability:** Guided onboarding checklist for sideloaded **Restricted Settings** (`App Info → ⋮ → Allow restricted settings`), Battery Unrestricted, Auto-Launch, and permission auto-reset disable.

---

## 5. Phased Implementation & 3-Agent Review Loop

After **each milestone**, we compile, run unit/instrumentation tests, install the APK on the Realme C75 via ADB, verify button interactivity & capture screenshots, and run a **3-agent review panel** (`Gemini 4 Neon high`, `GPT-6.1 SOL medium`, `Claude Sonnet 5.5 medium`) to audit UI interactivity, snappiness, accounting correctness, and edge cases—then fix findings before moving on.

| Milestone | Scope & Deliverables | Verification & Review Gate |
|---|---|---|
| **M0: Toolchain & App Shell** | Portable JDK 17 + Android SDK (`platforms;android-36`, `build-tools;35.0.0`), Gradle 8.13 wrapper, git repo, multi-module skeleton, `NagareTheme` (Dark/Light + `tnum`), 4-tab nav shell (**Home/Ledger/Insights/Vault**), Quick-Add FAB, Top-Bar & empty states. | `./gradlew :app:assembleDebug` + install on Realme C75 + screenshots (Dark & Light) + 3-agent review. |
| **M1: Ledger Engine & Room DB** | `:core:model`, `:core:ledger`, `:core:database`, `:core:sync`, `:core:voice` — exact paisa math, ULIDs, balanced posting engine, Room v1 schema, SQLite triggers, `SyncOutbox` & `PendingVoiceJob` stubs, atomic `LedgerCommandService`, seeded default accounts/categories. | Full JVM posting invariant tests + Room SQLite trigger/rollback/idempotency tests + 3-agent review. |
| **M2: Vault (Accounts/IOUs) & Quick-Add Sheet** | Full **Vault** tab (Accounts CRUD, Opening Balance, Transfer+Fee sheet, People/IOUs + partial/full Settle Up) + Sub-5s **Quick-Add Bottom Sheet** (custom keypad, `00`, inline math, zero IME jump, haptics, Outflow/Inflow/Transfer/IOU). | End-to-end balance & transfer/IOU tests + APK deploy + live tap/keypad/settlement screenshots + 3-agent review. |
| **M3: Home Summary, Ledger Statements & CSV** | Full **Home** tab (Hero balance, Account Pills, Week/Month/Year Flow Card, Needs Note banner, recent list) + full **Ledger** tab (search, multi-filter chips, sticky daily headers, running balance, inline `+ Note` editor, swipe actions + 4s Undo, Transaction Detail sheet, CSV export). | Query accuracy tests + backdated edit/delete tests + live APK scroll/filter/inline-note screenshots + 3-agent review. |
| **M4: Pakistani SMS/Notif Engine & Capture Hub** | Pure-Kotlin `:core:sms` (44+ Pakistani fixtures, Urdu/English, OTP/promo filter, dedup), Android `SmsReceiver` + `NotificationListenerService` + `WorkManager`, **SMS Capture Hub** (`Review`, `Rules`, `Simulator`, Historical Backfill), SMS Balance Reconciliation + 1-tap Reconcile, Realme UI 5.0 onboarding checklist. | 44+ parameterized SMS parser unit tests + live Simulator/Review/Reconciliation tests on Realme C75 + screenshots + 3-agent review. |
| **M5: Insights Charts, Settings & Hardening** | Pure Compose Canvas **Insights** tab (Inflow/Outflow bars, Net Trend line with touch scrub + haptics, Category Donut with tap-to-drill-down, Account distribution, Top Merchants/People, Savings Rate), **Settings** (Theme, Privacy mode, Comma format, JSON Backup/Restore, Sync & Voice roadmap), 10k-txn perf/90Hz `dumpsys gfxinfo` check. | Period boundary & chart math tests + release/profileable 90Hz frame pacing check + full UI interaction walkthrough + final 3-agent sign-off. |
