## Chaos Tamer v1.1.0 — Reliability & Safety Fix Release

A bug-fix update for both the **Chrome extension** and the **Android app**. Install it over v1.0.0 — your accounts, tags, queue and rate-limit history are kept (the APK is signed with the same key, `versionCode 2`).

### Safety fixes
- **Stop / Pause / Emergency stop now reach every Instagram tab.** Previously they were sent to one tab only, so a run started in another tab kept unfollowing.
- **Unfollows are always counted.** An unfollow confirmed right before you pressed Stop/Pause was not added to the 1h/24h limits.
- **Human-like pacing survives Pause → Resume / Stop → Start** (no more back-to-back unfollows), and an emergency stop can no longer be hidden by a late "stopped" status.
- **Correct cooldown when you are over the cap** (e.g. after lowering a limit or manual unfollows), and timestamps from a clock that moved backwards no longer vanish.
- **Importing a backup never resets today's limits or clears an active emergency lock**; "Replace" now asks for confirmation, merges keep your newer Migrate/Drop decisions, and imports are refused while a scan/run is active.
- **Private-account unfollows are verified properly** (no more "unfollowed" when Instagram's second confirmation appeared late), and a leftover "Unfollow?" dialog can't be confirmed for the wrong account.
- **Fewer false emergency stops:** text in DMs and Instagram's generic Persian "Retry" label no longer trip the breaker.

### Side panel fixes
- Safety-limit edits are no longer reverted every second while the runner is active; number fields accept typed values normally.
- The account list no longer goes blank after an empty filter and no longer jumps back to the last stepped profile.
- Space-to-step ignores key-repeat and double presses; undoing "Done" gives the warm-up slot back.
- Persian search works with Arabic/Persian letter variants; CSV export opens correctly in Excel (UTF-8 BOM) and is protected against formula injection.
- Backups can no longer point profile links at non-Instagram sites; usernames like `constructor` are stored correctly.

### Android fixes
- No more app crash when Android kills the WebView renderer; the run is paused and the app recovers.
- "Switch IG Account" now really stops a running scan/unfollow before signing out.
- Live progress no longer rewrites the whole state file every second (smoother UI, less flash wear); store errors no longer crash the app.
- Exports survive the app being killed while the save dialog is open; plain-`http` bio links open in your browser.
- Data is excluded from Android 12+ device-to-device transfer, matching the app's no-backup setting.

---

### Release Assets
| Platform | Download File | Versioned Mirror |
| :--- | :--- | :--- |
| **Chrome / Chromium (Desktop MV3)** | **`chaos-tamer.zip`** | `chaos-tamer-v1.1.0.zip` |
| **Android 8.0–14+ (Samsung One UI 5.1 Ready)** | **`chaos-tamer-android.apk`** | `chaos-tamer-android-v1.1.0.apk` |

---

### How to Install on Desktop Chrome (`chaos-tamer.zip`)
1. Download **`chaos-tamer.zip`** below and extract it to a permanent folder on your computer.
2. Open Chrome and go to `chrome://extensions`.
3. Enable **Developer mode** (top-right toggle).
4. Click **Load unpacked** and select the extracted folder (containing `manifest.json`).
5. Pin **Chaos Tamer** in your Chrome toolbar and click its icon on `https://www.instagram.com/`.

---

### How to Install on Android / Samsung One UI 5.1 (`chaos-tamer-android.apk`)
1. Download **`chaos-tamer-android.apk`** directly on your phone (or transfer it from your PC via **Samsung Quick Share**, USB cable, or Google Drive).
2. Open Samsung **My Files** → **Downloads** and tap **`chaos-tamer-android.apk`**.
3. If One UI 5.1 prompts *"For your security, your phone currently isn't allowed to install unknown apps from this source"*:
   - Tap **Settings** → toggle **Allow from this source** ON for **My Files** → tap **Install**.
4. If Google Play Protect displays *"Unrecognized app developer"* (normal for self-signed personal APKs), tap **More details** → **Install anyway**.
5. Launch **Chaos Tamer** from your home screen or app drawer:
   - Tap **`Instagram`** or **`Split View`**, sign into your Instagram account, open your **Following** list, and tap **`Scan`**.
   - When moving from your old page to your new page on the same phone, tap **`⋮` → `Switch IG Account (Clear IG Login)`** to sign out of Instagram *without* losing your extracted Chaos Tamer triage list or safety gauges — or use **`Data & Limits` → `Share Backup via Quick Share / Apps`** to sync `chaos-tamer-backup.json` with PC Chrome!

---
*Crafted by [@mhrshadfm](https://www.instagram.com/mhrshadfm/)*
