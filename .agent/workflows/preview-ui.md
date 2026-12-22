---
description: Launch Vite Side Panel preview in mock-bridge mode with 180 seeded Instagram accounts and verify interactive flows
---

// turbo-all

# `/preview-ui` — Interactive Side Panel Preview (180-Account Mock Bridge)

Follow these steps to preview and test the **Chaos Tamer** Side Panel UI locally outside Chrome Extension context using the deterministic 180-account mock bridge (`src/lib/chromeBridge.ts` + `src/lib/mockSeed.ts`):

1. Ensure icons exist in `public/icons/`:
   ```bash
   npm run icons
   ```

2. Start the Vite Side Panel development server (`vite.sidepanel.config.ts` automatically rewrites `/` to `/sidepanel.html`):
   ```bash
   npm run dev
   ```

3. Instruct the Browser Subagent (or open a browser at `http://localhost:5173/`) resized to Side Panel viewport width (`400x820`) and verify the following interactive flows:
   - **Branding & Theme:** Confirm the white Chaos Tamer geometric emblem (`logo-white.png`), title **Chaos Tamer**, **`by @mhrshadfm`** attribution, `DEV MOCK` pill, and Dark/Light theme toggle render cleanly with zero contrast issues.
   - **Seeded State & Search:** Confirm 180 mock Instagram accounts load immediately across `Following`, `Queue`, and `Migrate` tabs; test instant `@username` / `displayName` search and filter pills in the `Following` tab.
   - **Bulk Intent & Queueing:** Use `Select Visible` and bulk toolbar controls to toggle `Keep for New Page` (`migrate`) vs `Drop Forever` (`drop`) intents and move accounts into the Unfollow Queue.
   - **Simulated Queue Execution & Rate Gauges:** Open the `Queue` tab, click `Start Safe Auto-Unfollow`, verify the live per-second countdown (`Next unfollow (@...) in Xs`), `Pause`/`Resume`/`Stop` controls, and live `1h` / `24h` rolling rate-limit gauges in the Top Sticky Bar (`Old Page: Prune` vs `New Page: Follow`).
   - **Migrate Hub & JSON Backup Export:** Test clicking a profile row or `Open Next Profile` (`Space` shortcut) in `Migrate` (`Visiting` indicator + `Done` toggle), then open `Data & Limits` and trigger **Export JSON Backup** (`chaos-tamer-backup.json`) and **Export CSV**, verifying zero console or page errors.
