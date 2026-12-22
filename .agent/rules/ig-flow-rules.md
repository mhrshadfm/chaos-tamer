# Chaos Tamer — Workspace Architectural Rules & Safety Invariants

**Extension:** Chaos Tamer (`v1.1.0`)  
**Creator:** `@mhrshadfm`  
**Architecture:** Chrome Extension Manifest V3 (Background Service Worker + Self-Contained Content Script + React Side Panel)

All code, scripts, and reviews in this workspace MUST strictly adhere to the following **4 Non-Negotiable Invariants**:

---

## 1. Zero Obfuscated Selectors
- **Strictly Forbidden:** Never rely on, hardcode, or query Instagram's ephemeral/minified CSS class names (such as `_aacl`, `_aaco`, `x1lliihq`, `x9f619`, etc.) anywhere in `src/`. Instagram rotates compiled Atomic CSS classes regularly, causing silent breakage.
- **Strictly Required:** Locate DOM targets exclusively via resilient semantic signals:
  - **ARIA Roles & Attributes:** `div[role="dialog"]`, `button`, `[role="button"]`, `[role="progressbar"]`, `svg[aria-label]`.
  - **Semantic HTML Landmarks:** `header`, `main`, `img`, `svg`, `a[href]`.
  - **Pathname & Href Regex:** `/^\/([a-zA-Z0-9._]{1,30})\/?$/` with explicit exclusion of reserved routes (`explore`, `reels`, `stories`, `direct`, `p`, `reel`, `tv`, `accounts`, `challenge`, `about`, `legal`, `privacy`, `session`, `directory`).
  - **Computed Scroll Geometry:** `getComputedStyle(el).overflowY` (`'auto'` or `'scroll'`) combined with `el.scrollHeight > el.clientHeight`.
  - **Bilingual English + Persian Text Heuristics:** Normalized case-insensitive and ZWNJ-stripped (`\u200C`, `\u200F`, Arabic `ي`/`ك` -> Persian `ی`/`ک`) matching for `Following` (`دنبال میکنید`), `Requested` (`درخواست شده`), `Unfollow` (`لغو دنبال کردن`), `Follow` / `Follow Back` (`دنبال کردن` / `دنبال کردن متقابل`), and restriction phrases (`try again later`, `we restrict certain activity`, `feedback_required`, `تلاش مجدد`, `محدود کردهایم`).

---

## 2. Self-Contained Content Script (Standalone IIFE)
- Chrome Manifest V3 content scripts declared in `manifest.json` (`content_scripts`) do **not** execute as ES modules by default and break if Rollup emits top-level `import` / `export` statements or code-split chunk imports.
- `dist/content.js` MUST be compiled via dedicated `vite.content.config.ts` with:
  - `format: "iife"`
  - `name: "ChaosTamerContent"`
  - `inlineDynamicImports: true`
- `scripts/verify-dist.mjs` enforces that `dist/content.js` has **zero** top-level `import` or `export` statements (`/^\s*(import|export)\b/m`).
- Content scripts must guard against duplicate initialization (`window.__chaosTamerInitialized`) and cleanly disconnect `MutationObserver` instances and timers on stop/completion.

---

## 3. Atomic Storage Mutations (Serialized Promise Mutex)
- Concurrent `chrome.storage.local.get` -> modify -> `chrome.storage.local.set` calls across batch scraping, passive click tracking, auto-unfollow ticks, and Side Panel bulk actions cause lost-update race conditions.
- **All** mutations to `chrome.storage.local` (`chaos_tamer_state_v1`) MUST route through the Background Service Worker (`src/background/store.ts`) inside a serialized **Promise Mutex Queue** (`StorageMutex`).
- Content scripts and Side Panel components must never write directly to `chrome.storage.local`; they dispatch typed `ExtensionMessage` payloads via `chrome.runtime.sendMessage` (or `chromeBridge.ts`) and subscribe passively to state updates.

---

## 4. 100% Cross-Platform Pure-Node Tooling
- **Strictly Forbidden:** Never use POSIX-only shell commands (`rm -rf`, `mkdir -p`, `cp -r`, `zip`, `unzip`) or OS-specific PowerShell cmdlets in `package.json` scripts or build tooling.
- **Strictly Required:** Every build, clean, icon generation, verification, and release ZIP packaging step in `scripts/*.mjs` MUST use **100% pure Node.js built-in modules** (`node:fs`, `node:path`, `node:zlib`, `node:url`) so builds succeed identically on Windows, macOS, and Linux with zero native binary dependencies.
