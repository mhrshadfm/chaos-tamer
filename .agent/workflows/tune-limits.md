---
description: Recalibrate hourly/24h rolling limits, Box-Muller Gaussian delay bounds, and batch micro-break intervals, then rebuild
---

// turbo-all

# `/tune-limits` — Recalibrate Rate Limits & Humanized Pacing

Follow these steps to tune default account-protection thresholds, Gaussian action pacing, and batch micro-breaks for **Chaos Tamer**:

1. Open and inspect the rate-limiting configuration and math modules:
   - `src/lib/constants.ts` (`DEFAULT_SAFETY_SETTINGS`, `HOUR_MS`, `DAY_MS`)
   - `src/lib/rateLimiter.ts` (`evaluateRateLimit`, `sampleTruncatedGaussianSec`, `pruneRollingTimestamps`)

2. Review and adjust the default safety parameters safely within Instagram anti-automation tolerances:
   - **Rolling Caps (`limits`):**
     - `old_prune` (Unfollow mode): default `15 / hour`, `80 / 24h`.
     - `new_warmup` (New account follow warm-up): default `10 / hour`, `35 / 24h`.
   - **Truncated Box-Muller Gaussian Delay (`automationConfig.minDelaySec` / `maxDelaySec`):**
     - Ensure `minDelaySec <= maxDelaySec` (default `28s–58s`, centered at `(min + max) / 2` with `sigma = (max - min) / 4`).
   - **Batch Micro-Breaks (`batchSizeBeforeBreak`, `breakMinMinutes`, `breakMaxMinutes`):**
     - Default pause of `5–8 minutes` every `12` unfollows in a session.
   - **Zone Thresholds:** `< 0.70` (`safe`), `0.70–0.99` (`caution`), `>= 1.0` (`locked` with exact rolling `nextSlotAvailableInMs` calculation).

3. Run the `/build-ext` verification pipeline to ensure strict TypeScript compliance and regenerate `dist/`:
   ```bash
   npm run typecheck
   npm run build
   node scripts/verify-dist.mjs
   ```
