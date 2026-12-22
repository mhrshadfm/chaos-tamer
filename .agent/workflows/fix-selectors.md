---
description: Inspect and update semantic Instagram DOM queries, scroll container detection, and English/Persian labels without touching UI or storage
---

// turbo-all

# `/fix-selectors` — Update Semantic Instagram DOM Selectors

Follow these steps when Instagram adjusts modal markup, button wrappers, or localized text labels:

1. Inspect ONLY the isolated content-script DOM query layer (do **not** modify `src/sidepanel/`, `src/background/`, or storage schema):
   - `src/content/selectors.ts`
   - `src/content/scraper.ts`
   - `src/content/observer.ts`

2. Verify and update semantic query strategies while strictly preserving `.agent/rules/ig-flow-rules.md` (**zero** obfuscated classes like `_aacl` or `x1lliihq`):
   - **Active Dialog Resolution (`findActiveDialog`):** Confirm visible `div[role="dialog"]` detection distinguishes between the Following list modal (contains profile `a[href]` rows) and the topmost Unfollow confirmation dialog.
   - **Scroll Container Detection (`findScrollableModalContainer`):** Check descendant traversal for `getComputedStyle(el).overflowY` in `['auto', 'scroll']` where `el.scrollHeight > el.clientHeight`, plus list-container fallback when few rows are mounted.
   - **Text Normalization & Bilingual Labels (`normalizeUiText`, `classifyButtonLabel`):** Ensure Arabic `ي`/`ك` -> Persian `ی`/`ک` normalization and ZWNJ (`\u200C`, `\u200F`) stripping cover all English and Persian button states (`Following` / `دنبال میکنید`, `Requested` / `درخواست شده`, `Unfollow` / `لغو دنبال کردن`, `Follow` / `Follow Back` / `دنبال کردن` / `دنبال کردن متقابل`) and restriction phrases (`try again later`, `we restrict certain activity`, `feedback_required`, `تلاش مجدد`, `محدود کردهایم`).
   - **Profile Row Extraction (`extractAccountsFromContainer`):** Confirm `href` regex `/^\/([a-zA-Z0-9._]{1,30})\/?$/`, reserved-route exclusion, `displayName` extraction, avatar `img[src]`, and `svg[aria-label]` verified badge checks.

3. Run typecheck, build, and bundle verification to ensure `dist/content.js` remains a clean standalone IIFE:
   ```bash
   npm run typecheck
   npm run build
   ```
