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

test('exporters: one impossible date in a damaged backup does not break the CSV export', async () => {
  const { serializeAccountsCsv, validateAndNormalizeBackup } = await importTsModule('src/lib/exporters.ts');
  const { valid, state } = validateAndNormalizeBackup({
    schemaVersion: 1,
    accounts: {
      // 1766966400000 with two digits too many: past the last day that Date can represent.
      broken: { status: 'migrated_following', unfollowedAt: 176696640000000000, migratedAt: 1766966400000 },
      fine: { status: 'unfollowed_dropped', intent: 'drop', unfollowedAt: 1766966400000 },
    },
  });
  assert.equal(valid, true);

  const [, broken, fine] = serializeAccountsCsv(Object.values(state.accounts)).split('\r\n');
  assert.equal(
    broken,
    'broken,broken,https://www.instagram.com/broken/,migrated_following,migrate,,2025-12-29T00:00:00.000Z',
  );
  assert.equal(
    fine,
    'fine,fine,https://www.instagram.com/fine/,unfollowed_dropped,drop,2025-12-29T00:00:00.000Z,',
  );
});
