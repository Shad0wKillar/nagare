# Nagare

**Personal money, accounts, bills, and lending tracker for Android** — built for everyday life in Pakistan and completely private on your phone.

<p align="center">
  <a href="https://github.com/Shad0wKillar/nagare/releases/latest/download/nagare-latest.apk">
    <img src="https://img.shields.io/badge/Download%20Nagare%20for%20Android-One--Click%20APK-00B4D8?style=for-the-badge&logo=android&logoColor=white" alt="Download Nagare APK" height="44" />
  </a>
</p>

<p align="center">
  <a href="https://github.com/Shad0wKillar/nagare/releases/latest/download/nagare-latest.apk"><strong>Direct Download: nagare-latest.apk</strong></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/Shad0wKillar/nagare/releases">All Releases</a>
  &nbsp;·&nbsp;
  Android 8.0+
</p>

---

## How to Download & Install (Step-by-Step)

You do **not** need a GitHub account or any technical knowledge. Just follow these steps on your Android phone:

1. **Tap the blue button above** (or tap [**Direct Download: nagare-latest.apk**](https://github.com/Shad0wKillar/nagare/releases/latest/download/nagare-latest.apk)).
   - Your phone will immediately start downloading a file called `nagare-latest.apk`.
   - If Chrome or your browser says *"File might be harmful"*, tap **Download anyway** — Android shows this message for every app downloaded outside the Play Store.
2. **Open the downloaded file.**
   - Tap **Open** when the download finishes, or open your phone's **Files / Downloads** app and tap `nagare-latest.apk`.
3. **Allow installing apps from your browser (first time only).**
   - If Android asks for permission to install apps from Chrome/Files, tap **Settings**, turn on **Allow from this source**, and tap Back.
4. **Tap Install**, then tap **Open** when it finishes.
5. **You're ready!** Your data stays completely on your phone — no sign-up, no ads, and no subscription required.

### Optional: Automatic Bank & Wallet Messages (Android 14+)

If you want Nagare to automatically log SMS or app alerts from Meezan Bank, JazzCash, Easypaisa, SadaPay, NayaPay, HBL, UBL, Alfalah, MCB, ABL, or SCB:

1. Open **Nagare → Settings → Bank & wallet messages**.
2. Tap **Allow SMS** and/or **Allow app alerts**.
3. If Android 14+ blocks the permission toggle (*"Restricted setting"*):
   - Tap **App Info** inside that screen (or go to your phone's **Settings → Apps → Nagare**),
   - Tap the **⋮** menu in the top-right corner,
   - Tap **Allow restricted settings**, then return and enable the permission.

### How to Update Later

Whenever a new version is released, simply tap the same [**Download Nagare**](https://github.com/Shad0wkillar/nagare/releases/latest/download/nagare-latest.apk) link at the top of this page and tap **Update**. Your accounts, entries, people, and bills stay safe.

> **Upgrading from an early test build?** If Android says *"App not installed as package conflicts with an existing package"*, open your old Nagare app → **Settings → Save backup** (or **Export JSON**), uninstall the old copy, install `nagare-latest.apk`, and tap **Settings → Restore file**. After that, all future updates will install directly without uninstalling.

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
<summary><strong>For Maintainers & Developers (Publishing Releases & Building from Source)</strong></summary>

### Publishing a One-Click Release on GitHub

This repository includes [`.github/workflows/release-apk.yml`](.github/workflows/release-apk.yml), which automatically tests, builds the release APK, and publishes `nagare-latest.apk` so the one-click download link at the top of this README always serves the newest version.

**Option A — Tag & push:**
```bash
git tag v1.0.0
git push origin v1.0.0
```

**Option B — Manual button in GitHub:**
1. Open the repository's **Actions** tab on GitHub.
2. Select **Build & Publish Nagare APK**.
3. Click **Run workflow**, enter a version tag (e.g. `v1.0.0`), and click **Run workflow**.

> **Recommended for seamless updates:** Add a persistent Android signing keystore to GitHub Repository Secrets (`NAGARE_KEYSTORE_BASE64`, `NAGARE_KEYSTORE_PASSWORD`, `NAGARE_KEY_ALIAS`, `NAGARE_KEY_PASSWORD`) so future releases keep the exact same signing key and users can update in-place without uninstalling. Without those secrets, CI signs with an ephemeral debug key (works for first-time installs, but upgrades require uninstalling first).

### Building Locally

Requires **JDK 17** and Android SDK (`compileSdk 36`, `minSdk 26`):

```bash
# Run unit tests
./gradlew test

# Build debug or release APK
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

</details>
