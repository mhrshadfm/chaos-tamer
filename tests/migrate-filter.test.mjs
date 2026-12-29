import assert from 'node:assert/strict';
import { dirname, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';

const rootDir = resolve(dirname(fileURLToPath(import.meta.url)), '..');

test('migrate list: "Include still-following" also shows accounts waiting in the unfollow queue', async () => {
  const { outputFiles } = await build({
    entryPoints: [resolve(rootDir, 'src/lib/migrateFilter.ts')],
    bundle: true,
    write: false,
    format: 'esm',
  });
  const { isReadyToMigrate } = await import(
    `data:text/javascript;base64,${Buffer.from(outputFiles[0].text).toString('base64')}`
  );
  const ready = (includeFollowing) =>
    [
      ['following', 'migrate'],
      ['queued_unfollow', 'migrate'],
      ['unfollowed_migrate', 'migrate'],
      ['migrated_following', 'migrate'],
      ['migrated_requested', 'migrate'],
      ['following', 'drop'],
      ['queued_unfollow', 'drop'],
      ['unfollowed_dropped', 'drop'],
    ]
      .filter(([status, intent]) => isReadyToMigrate({ status, intent }, includeFollowing))
      .map(([status]) => status);

  assert.deepEqual(ready(false), ['unfollowed_migrate']);
  assert.deepEqual(ready(true), ['following', 'queued_unfollow', 'unfollowed_migrate']);
});
