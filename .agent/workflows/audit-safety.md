---
description: Audit codebase for obfuscated selectors, circuit-breaker coverage, storage mutex atomicity, observer leaks, and MV3 CSP safety
---

// turbo-all

# `/audit-safety` — Comprehensive Safety & MV3 Compliance Audit

Execute the following checks across the workspace to guarantee account safety, architectural integrity, and Chrome Web Store Manifest V3 compliance:

1. **Zero Obfuscated Instagram Selectors:**
   Scan `src/` to verify zero occurrences of ephemeral Instagram Atomic CSS classes (e.g., `_aacl`, `_aaco`, `x1lliihq`, `x9f619`). Confirm all queries in `src/content/selectors.ts` use semantic ARIA roles, `href` regexes, computed `overflowY`, and normalized English + Persian text heuristics.

2. **Emergency Circuit-Breaker Coverage:**
   Inspect `src/content/selectors.ts` and `src/content/observer.ts` to verify continuous detection of restriction/action-block phrases in both English and Persian (`try again later`, `we restrict certain activity`, `feedback_required`, `تلاش مجدد`, `محدود کردهایم`) and confirm `TRIP_CIRCUIT_BREAKER` immediately halts both `scraper` and `autoUnfollow`.

3. **Atomic Storage Mutex Verification:**
   Inspect `src/background/store.ts`, `src/content/`, and `src/sidepanel/` to ensure every `chrome.storage.local` write passes exclusively through the serialized `StorageMutex` queue in the Background Service Worker with zero direct storage writes from UI or content scripts.

4. **MutationObserver & Timer Lifecycle Hygiene:**
   Inspect `src/content/scraper.ts`, `src/content/observer.ts`, and `src/content/autoUnfollow.ts` to verify:
   - Duplicate content-script injection is prevented via `window.__chaosTamerInitialized`.
   - Scraper `MutationObserver` disconnects cleanly on `stop()`, `completed`, or `error`.
   - Synthetic Mode B clicks are excluded from Mode A passive double-counting.

5. **Manifest V3 CSP, Standalone IIFE & Cross-Platform Build Check:**
   - Confirm `package.json` contains zero POSIX-only shell commands (`rm -rf`, `mkdir -p`, `cp -r`).
   - Confirm `public/manifest.json` uses minimal permissions (`storage`, `sidePanel`, `tabs`, `alarms`), host scope `https://www.instagram.com/*`, and zero remote code / `eval` / inline scripts.
   - Run full typecheck, build, and bundle inspection:
     ```bash
     npm run typecheck
     npm run build
     node scripts/verify-dist.mjs
     ```
