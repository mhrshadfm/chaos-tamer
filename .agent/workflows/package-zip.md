---
description: Execute a clean production build and package dist/ into cross-platform release ZIP archives
---

// turbo-all

# `/package-zip` — Production Build & Release ZIP Packaging

Follow these steps to compile **Chaos Tamer** (`by @mhrshadfm`) from clean source and generate ready-to-distribute Chrome Extension `.zip` archives using 100% pure Node.js (`node:zlib` + PKZIP):

1. Run strict TypeScript validation:
   ```bash
   npm run typecheck
   ```

2. Run the full clean production build and artifact verification (`clean.mjs` -> `generate-icons.mjs` -> Side Panel + Background SW + Content IIFE builds -> `verify-dist.mjs`):
   ```bash
   npm run build
   ```

3. Run the pure-Node cross-platform ZIP packager to create both release archives from `dist/`:
   ```bash
   node scripts/zip-dist.mjs
   ```

4. Verify that both archives exist, are non-empty, and use normalized forward-slash entry paths with `manifest.json` at the archive root:
   - `release/chaos-tamer.zip`
   - `release/ig-flow-migrator.zip`
