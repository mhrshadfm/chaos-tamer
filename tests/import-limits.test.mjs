import assert from 'node:assert/strict';
import { dirname, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';

const rootDir = resolve(dirname(fileURLToPath(import.meta.url)), '..');

async function importTsModule(relativePath) {
  const result = await build({
    entryPoints: [resolve(rootDir, relativePath)],
    bundle: true,
    write: false,
    format: 'esm',
    platform: 'browser',
    target: 'es2022',
  });
  return import(`data:text/javascript;base64,${Buffer.from(result.outputFiles[0].text).toString('base64')}`);
}

const importedSafety = async (safety) => {
  const { validateAndNormalizeBackup } = await importTsModule('src/lib/exporters.ts');
  const result = validateAndNormalizeBackup({ schemaVersion: 1, accounts: {}, safety });
  assert.equal(result.valid, true, result.error);
  return result.state.safety;
};

test('exporters: a backup cannot loosen the limits further than the sliders in Data & Limits', async () => {
  const { limits, automationConfig } = await importedSafety({
    limits: {
      old_prune: { maxPerHour: 100000, maxPerDay: 100000 },
      new_warmup: { maxPerHour: 100000, maxPerDay: 100000 },
    },
    automationConfig: {
      minDelaySec: 1,
      maxDelaySec: 1,
      batchSizeBeforeBreak: 100000,
      breakMinMinutes: 0,
      breakMaxMinutes: 0,
    },
  });
  assert.deepEqual(limits, {
    old_prune: { maxPerHour: 60, maxPerDay: 250 },
    new_warmup: { maxPerHour: 45, maxPerDay: 160 },
  });
  assert.deepEqual(
    { ...automationConfig, profileFallback: undefined, autoResumeAfterCooldown: undefined },
    {
      minDelaySec: 10,
      maxDelaySec: 15,
      batchSizeBeforeBreak: 40,
      breakMinMinutes: 1,
      breakMaxMinutes: 2,
      profileFallback: undefined,
      autoResumeAfterCooldown: undefined,
    },
  );
});

test('exporters: limits inside the slider ranges, and stricter ones, are imported unchanged', async () => {
  const wanted = {
    limits: {
      old_prune: { maxPerHour: 1, maxPerDay: 3 },
      new_warmup: { maxPerHour: 45, maxPerDay: 160 },
    },
    automationConfig: {
      minDelaySec: 200,
      maxDelaySec: 300,
      batchSizeBeforeBreak: 2,
      breakMinMinutes: 40,
      breakMaxMinutes: 60,
      profileFallback: true,
      autoResumeAfterCooldown: false,
    },
  };
  const { limits, automationConfig } = await importedSafety(wanted);
  assert.deepEqual({ limits, automationConfig }, wanted);
});
