---
description: Typecheck, compile all MV3 targets (Side Panel, Background SW, IIFE Content Script), and verify dist artifacts and icons
---

// turbo-all

# `/build-ext` — Build & Verify Chaos Tamer Extension

Follow these steps to perform a clean, deterministic production build of **Chaos Tamer** (`by @mhrshadfm`) and validate all Chrome MV3 artifacts:

1. Run strict TypeScript type-checking across `src/` with zero emitted files:
   ```bash
   npm run typecheck
   ```
   If any TypeScript error (`strict`, `noUnusedLocals`, `noUnusedParameters`, `noImplicitReturns`) occurs, fix the source types before proceeding.

2. Execute the full cross-platform multi-target build pipeline (clean `dist/`, generate crisp white PNG icons from `assets/chaos-tamer-source.png`, bundle `sidepanel.html`, `background.js`, and standalone IIFE `content.js`, and run verification):
   ```bash
   npm run build
   ```

3. Run the standalone distribution verifier explicitly to confirm `dist/manifest.json`, `dist/background.js`, `dist/content.js`, `dist/sidepanel.html`, `dist/icons/logo-white.png`, and `dist/icons/icon-{16,32,48,128}.png` exist, have valid PNG magic headers, valid JSON syntax, and zero top-level `import`/`export` statements in `dist/content.js`:
   ```bash
   node scripts/verify-dist.mjs
   ```

4. Confirm exit code `0` across all commands. The unpacked extension in `dist/` is now ready to load via `chrome://extensions` -> **Developer mode** -> **Load unpacked**.
