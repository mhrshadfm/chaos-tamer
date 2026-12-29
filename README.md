<div align="center">

<img src="docs/images/icon-128.png" alt="Chaos Tamer Logo" width="110" height="110" />

# Chaos Tamer

**Instagram Following Cleanup & Account Migration for Chrome and Android**  
Created & Owned by **[@mhrshadfm](https://www.instagram.com/mhrshadfm/)**

[![Manifest V3](https://img.shields.io/badge/Chrome_Extension-Manifest_V3-4285F4?style=for-the-badge&logo=googlechrome&logoColor=white)](#install-the-chrome-extension)
[![Creator](https://img.shields.io/badge/Created_by-%40mhrshadfm-E4405F?style=for-the-badge&logo=instagram&logoColor=white)](https://www.instagram.com/mhrshadfm/)
[![Android App](https://img.shields.io/badge/Android_App-8.0_or_newer-0F9D58?style=for-the-badge&logo=android&logoColor=white)](#install-the-android-app)
[![License: MIT](https://img.shields.io/badge/License-MIT-f59e0b?style=for-the-badge)](LICENSE)

<br />

<img src="docs/images/social-preview.png" alt="Chaos Tamer by @mhrshadfm Banner" width="100%" />

</div>

---

## Overview

**Chaos Tamer** (by **[@mhrshadfm](https://www.instagram.com/mhrshadfm/)**) helps you clean up a crowded Instagram **Following** list and move the accounts you care about to a new page. It comes as a **Chrome extension** that opens in the browser's side panel, and as a standalone **Android app**.

It scans your Following list, lets you mark each account as **Migrate** (keep it for the new page) or **Drop**, and then helps you with both jobs: unfollowing at a careful pace, and visiting the accounts you kept one by one so you can follow them from your new page.

Everything stays on your own device. There is no account to create, no server and no tracking.

---

## Key Features

- **Full Following scan** — Instagram only keeps part of a long list loaded while you scroll. Chaos Tamer collects accounts at every step of the scroll, with short pauses along the way, so accounts that scroll out of view are still saved.
- **Migrate or Drop** — Decide account by account, or select many at once. Search and filters work in English and Persian, and the list stays smooth with thousands of accounts.
- **Two ways to unfollow** — Unfollow by hand on Instagram and Chaos Tamer keeps count for you, or queue accounts and let **Start Safe Auto-Unfollow** do it with random waits and regular breaks.
- **Hourly and daily limits** — Your actions are counted over the last hour and the last 24 hours. When a limit is reached, auto-unfollow waits until there is room again.
- **Emergency stop** — If Instagram shows a restriction message in English or Persian, auto-unfollow stops at once.
- **One-tab migration** — Press **Space** or **Open Next Profile** to go through your saved accounts in a single Instagram tab, instead of opening a hundred.
- **Backup and export** — Save everything to a JSON file and load it in another Chrome profile or on your phone, or export the list as CSV for Excel.
- **English and Persian Instagram** — Works with the Instagram website in **English** and **فارسی**.
- **Dark and light themes**

---

## Screenshots

<table>
  <tr>
    <th align="center" width="25%">Following list</th>
    <th align="center" width="25%">Unfollow queue</th>
    <th align="center" width="25%">Migration</th>
    <th align="center" width="25%">Light theme</th>
  </tr>
  <tr>
    <td align="center" valign="top"><img src="docs/images/following-dark.png" alt="Following tab with Migrate and Drop choices" width="100%" /></td>
    <td align="center" valign="top"><img src="docs/images/queue-runner.png" alt="Queue tab while auto-unfollow is running" width="100%" /></td>
    <td align="center" valign="top"><img src="docs/images/migrate-hub.png" alt="Migrate tab with the list of saved accounts" width="100%" /></td>
    <td align="center" valign="top"><img src="docs/images/following-light.png" alt="Following tab in the light theme" width="100%" /></td>
  </tr>
</table>

<div align="center"><sub>The accounts in these screenshots are sample data.</sub></div>

---

## Installation

### Install the Chrome Extension

Needs Chrome 116 or newer.

1. Download [**`chaos-tamer.zip`**](https://github.com/mhrshadfm/chaos-tamer/releases/latest/download/chaos-tamer.zip) and extract it to a folder you will keep. Chrome loads the extension from that folder, so don't delete it.
2. Open `chrome://extensions` and turn on **Developer mode** (top right).
3. Click **Load unpacked** and choose the extracted folder, the one that contains `manifest.json`.
4. Pin **Chaos Tamer** to the toolbar, open [instagram.com](https://www.instagram.com/) and click its icon to open the side panel. If Instagram was already open, reload that tab first: Chaos Tamer can't scan it or count your actions there until you do.

### Install the Android App

Needs Android 8.0 or newer. The layout was designed with the Samsung Galaxy S20 FE (One UI 5.1) in mind.

1. On your phone, download [**`chaos-tamer-android.apk`**](https://github.com/mhrshadfm/chaos-tamer/releases/latest/download/chaos-tamer-android.apk).
2. Open the file. If your phone says it can't install unknown apps, tap **Settings**, turn on **Allow from this source**, then go back and tap **Install**.
3. If Play Protect says it doesn't recognize the developer, tap **More details → Install anyway**. This appears because the app isn't on Google Play.

**Updating:** install the new APK over the old one and your data is kept. For the extension, replace the files in the same folder and press **Reload** on `chrome://extensions`, then reload your open Instagram tabs. Every version is listed on the [Releases](https://github.com/mhrshadfm/chaos-tamer/releases) page and in the [changelog](CHANGELOG.md).

---

## How to Use

### 1. Clean Up Your Following List

1. Choose **Old Page: Prune** at the top of the panel.
2. On Instagram, open your profile and click **Following** so the list is visible.
3. Click **Scan Following** and wait for the scan to finish.
4. Mark accounts as **Migrate** or **Drop**.
5. Unfollow by hand, or add accounts to the **Queue** and click **Start Safe Auto-Unfollow**. Keep your Following list open while it runs.

### 2. Move to Your New Page

> [!TIP]
> On a computer, keep your old and new pages in two separate Chrome profiles, with the extension installed in both.

1. In the old page's profile, open **Data & Limits** and click **Export JSON Backup**.
2. In the new page's profile, open **Data & Limits**, go to **Import JSON Backup**, click **Choose .json Backup** and pick that file.
3. Switch to **New Page: Follow** and open the **Migrate** tab.
4. Press **Space** or **Open Next Profile** to open each account, and click **Follow** on Instagram yourself. Chaos Tamer marks it as done and counts it toward your limit.

The Migrate tab shows accounts you have already unfollowed. Turn on **Include still-following** to see the others too.

### On Android

- Use the buttons at the top to switch between **Chaos Tamer**, **Split View** and **Instagram**. In Split View, drag the handle to resize the two halves.
- To change from your old page to your new one, tap **⋮ → Switch IG Account (Clear IG Login)**. This signs you out of Instagram and keeps your Chaos Tamer list.
- To move your list between phone and computer, use **Data & Limits → Share Backup via Quick Share / Apps**.

---

## Safety Limits

These are the default settings. You can change all of them in **Data & Limits**.

| Setting | Old Page: Prune | New Page: Follow |
| :--- | :---: | :---: |
| **Most actions in 1 hour** | 15 | 10 |
| **Most actions in 24 hours** | 80 | 35 |
| **Wait between unfollows** | 28–58 seconds, random | You follow by hand |
| **Longer break** | 5–8 minutes after every 12 unfollows | — |

> [!WARNING]
> Careful pacing lowers the risk, but no tool can promise that Instagram won't restrict your account. Start slowly, don't raise the limits on a new page, and stop for a while if Instagram shows a warning.

---

## Privacy

- **Your data stays with you.** Accounts, choices and action history are stored only in your browser or in the app on your phone.
- **No tracking and no server.** Chaos Tamer doesn't send your data anywhere. It works on the Instagram page you already have open.
- **It never asks for your password.** You sign in on Instagram's own page.
- **Few permissions.** The extension uses `storage`, `sidePanel`, `tabs` and `alarms`, and can only access `https://www.instagram.com/*`. The Android app uses `INTERNET` and `ACCESS_NETWORK_STATE`.

---

## Build from Source

Needs [Node.js](https://nodejs.org/) 22 or newer. The Android build also needs JDK 17 and the Android SDK.

```bash
git clone https://github.com/mhrshadfm/chaos-tamer.git
cd chaos-tamer
npm install
npm run build
```

Then load the new `dist` folder with **Load unpacked** on `chrome://extensions`.

| Command | What it does |
| :--- | :--- |
| `npm run dev` | Opens the panel in your browser with 180 sample accounts, no Instagram needed |
| `npm run typecheck` | Checks the TypeScript types |
| `npm test` | Runs the tests |
| `npm run build` | Builds the extension into `dist/` |
| `npm run package` | Builds the extension and creates the release ZIP files |
| `npm run build:android` | Runs the Android tests and builds the signed APK |

<details>
<summary><strong>Project structure</strong></summary>

```text
chaos-tamer/
├── android/            # Android app (Kotlin) and its tests
├── assets/             # Original logo
├── docs/images/        # Logo, banner and screenshots used in this README
├── public/             # Extension manifest and icons
├── release/            # Release notes
├── scripts/            # Build, icon, packaging and APK scripts
├── src/
│   ├── background/     # Service worker and saved data
│   ├── content/        # Scanner, unfollow runner and Instagram page detection
│   ├── lib/            # Rate limits, backup and CSV export, shared helpers
│   ├── sidepanel/      # Side panel interface (React + Tailwind CSS)
│   └── types/          # Shared TypeScript types
├── tests/              # Automated tests
├── CHANGELOG.md
└── LICENSE
```

</details>

---

## Disclaimer

Chaos Tamer is an independent project. It is not affiliated with, endorsed by or sponsored by Instagram or Meta. Automated actions may go against Instagram's terms, so use it responsibly and at your own risk.

---

## Contributing

Found a bug or have an idea? [CONTRIBUTING.md](CONTRIBUTING.md) explains how to report it, run the project from source and send a change.

---

## Author & License

- **Creator & Owner:** [@mhrshadfm](https://www.instagram.com/mhrshadfm/)
- **License:** [MIT License](LICENSE)

If Chaos Tamer saved you some time, a ⭐ on this repository is appreciated.
