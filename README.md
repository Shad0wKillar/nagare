# Nagare

**Personal money, accounts, bills, and lending tracker for Android** — built for everyday life in Pakistan and completely private on your phone.

<p align="center">
  <a href="https://github.com/Shad0wKillar/nagare/releases/latest/download/nagare-latest.apk">
    <img src="https://img.shields.io/badge/Download%20Nagare%20for%20Android-Standard%20APK%20(Recommended)-00B4D8?style=for-the-badge&logo=android&logoColor=white" alt="Download Nagare Standard APK" height="44" />
  </a>
</p>

<p align="center">
  <a href="https://github.com/Shad0wKillar/nagare/releases/latest/download/nagare-latest.apk"><strong>Standard Edition (nagare-latest.apk)</strong></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/Shad0wKillar/nagare/releases/latest/download/nagare-sms-latest.apk">Auto-SMS Edition (nagare-sms-latest.apk)</a>
  &nbsp;·&nbsp;
  <a href="https://github.com/Shad0wKillar/nagare/releases">All Releases</a>
  &nbsp;·&nbsp;
  Android 8.0+
</p>

---

## Which Edition Should I Download?

| Edition | Best for | Play Protect on sideload | Download |
|---|---|---|---|
| **Standard Edition** *(Recommended)* | Almost everyone — full accounts, entries, bills, installments, insights, and backups. No SMS permissions requested. | Installs cleanly right from your phone's browser | [**Download nagare-latest.apk**](https://github.com/Shad0wKillar/nagare/releases/latest/download/nagare-latest.apk) |
| **Auto-SMS Edition** | Power users who also want Nagare to read bank/wallet SMS & app alerts automatically (Meezan, JazzCash, Easypaisa, NayaPay, SadaPay, HBL, UBL, etc.). | Blocked by Google Play Protect's Enhanced Fraud Protection if opened directly from Chrome/Files (see setup note below) | [**Download nagare-sms-latest.apk**](https://github.com/Shad0wKillar/nagare/releases/latest/download/nagare-sms-latest.apk) |

> **Both editions share the exact same app data and signing key.** You can switch between Standard and Auto-SMS at any time by installing the other APK on top — your accounts, entries, people, and bills stay untouched.

---

## How to Download & Install (Step-by-Step)

You do **not** need a GitHub account or any technical knowledge. Just follow these steps on your Android phone:

1. **Tap the blue button above** (or tap [**Standard Edition: nagare-latest.apk**](https://github.com/Shad0wKillar/nagare/releases/latest/download/nagare-latest.apk)).
   - Your phone will immediately start downloading `nagare-latest.apk`.
   - If Chrome or your browser says *"File might be harmful"*, tap **Download anyway** — Android shows this message for every app downloaded outside the Play Store.
2. **Open the downloaded file.**
   - Tap **Open** when the download finishes, or open your phone's **Files / Downloads** app and tap `nagare-latest.apk`.
3. **Allow installing apps from your browser (first time only).**
   - If Android asks for permission to install apps from Chrome/Files, tap **Settings**, turn on **Allow from this source**, and tap Back.
4. **Tap Install**, then tap **Open** when it finishes.
5. **You're ready!** Your data stays completely on your phone — no sign-up, no ads, and no subscription required.

### How to Update Later

Whenever a new version is released, simply tap the same download link for your edition at the top of this page and tap **Update**. Your accounts, entries, people, and bills stay safe.

> **Upgrading from an early test build?** If Android says *"App not installed as package conflicts with an existing package"*, open your old Nagare app → **Settings → Save backup** (or **Export JSON**), uninstall the old copy, install `nagare-latest.apk`, and tap **Settings → Restore file**. After that, all future updates will install directly without uninstalling.

---

<details>
<summary><strong>Installing the Auto-SMS Edition (Bank &amp; Wallet Messages)</strong></summary>

Because the Auto-SMS Edition includes SMS and notification-listener permissions, **Google Play Protect's Enhanced Fraud Protection** (active in Pakistan and several other countries) blocks installing `nagare-sms-latest.apk` directly from a phone browser or file manager (*"App blocked to protect your device"*).

You have two ways to install `nagare-sms-latest.apk`:

- **Option 1 (Phone only):** Temporarily pause Play Protect scanning: open **Google Play Store → tap your profile picture → Play Protect → ⚙️ Settings → turn off "Scan apps with Play Protect"**, install `nagare-sms-latest.apk`, and then **turn Play Protect right back on**.
- **Option 2 (From a PC via USB):** Connect your phone with USB Debugging enabled and run:
  ```bash
  adb install -r nagare-sms-latest.apk
  ```

After installing the Auto-SMS Edition:
1. Open **Nagare → Settings → Bank & wallet messages**.
2. Tap **Allow SMS** and/or **Allow app alerts**.
3. If Android 14+ blocks the permission toggle (*"Restricted setting"*):
   - Tap **App Info** inside that screen (or go to your phone's **Settings → Apps → Nagare**),
   - Tap the **⋮** menu in the top-right corner,
   - Tap **Allow restricted settings**, then return and enable the permission.

</details>

---

## What You Can Do with Nagare

- **All your wallets in one place** — Track Cash, JazzCash, Easypaisa, NayaPay, SadaPay, Bank accounts, Cards, Savings, or any custom account name, with exact decimal support (like `Rs. 0.47`).
- **Fast entry with full notes** — Log expenses, income, transfers, and lending in seconds. Tap any entry anytime to read full notes, check details, or edit.
- **Lending, borrowing & installments** — Track who owes you and who you owe, split loans into monthly or weekly installments with live progress (`Payment 2 of 5`), record partial or extra repayments, offset opposing balances, and keep dated notes for each person.
- **Variable & shared bills** — Track monthly or weekly bills like Electricity, Gas, Internet, Rent, or School Fees. For bills that change every month, Nagare asks you for the actual bill amount when due — and lets you log money given by **Family**, **Landlord**, or **Renters** without inflating your personal income or distorting your spending charts.
- **Clear spending insights** — See Money in, Money out, Net balance, daily averages, and category breakdowns by week, month, or year.
- **Private & backed up** — All data stays on your device by default, with one-tap backup files in Settings and optional password-locked Cloud Backup.

---

<details>
<summary><strong>For Maintainers &amp; Developers (Publishing Releases &amp; Building from Source)</strong></summary>

### Publishing a One-Click Release on GitHub

This repository includes [`.github/workflows/release-apk.yml`](.github/workflows/release-apk.yml), which automatically runs unit tests, verifies that the Standard APK contains zero SMS/NotificationListener permissions, builds both `standard` and `autosms` release APKs, and publishes:
- `nagare-latest.apk` / `nagare-<tag>.apk` (**Standard Edition**)
- `nagare-sms-latest.apk` / `nagare-sms-<tag>.apk` (**Auto-SMS Edition**)

**Option A — Tag & push:**
```bash
git tag v1.0.1
git push origin v1.0.1
```

**Option B — Manual button in GitHub:**
1. Open the repository's **Actions** tab on GitHub.
2. Select **Build & Publish Nagare APK**.
3. Click **Run workflow**, enter a version tag (e.g. `v1.0.1`), and click **Run workflow**.

> **Seamless in-place updates:** Configure the four GitHub Repository Secrets (`NAGARE_KEYSTORE_BASE64`, `NAGARE_KEYSTORE_PASSWORD`, `NAGARE_KEY_ALIAS`, `NAGARE_KEY_PASSWORD`) so every release keeps the exact same signing certificate.

### Building Locally

Requires **JDK 17** and Android SDK (`compileSdk 36`, `minSdk 26`):

```bash
# Run unit tests (both editions + core modules)
./gradlew test

# Build release APKs for both editions
./gradlew :app:assembleStandardRelease :app:assembleAutosmsRelease
```

</details>
