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

test('migrate tab: undoing "Done" puts an account back where it was', async () => {
  const stored = {};
  globalThis.chrome = {
    storage: {
      local: {
        get: async (key) => (key in stored ? { [key]: structuredClone(stored[key]) } : {}),
        set: async (items) => void Object.assign(stored, structuredClone(items)),
      },
    },
  };
  const store = await importTsModule('src/background/store.ts');
  const { statusBeforeDone } = await importTsModule('src/lib/undoDone.ts');
  const markDone = (username) => store.setAccountStatus(username, 'migrated_following', true);
  const undo = async (username) => {
    const { accounts } = await store.readState();
    return store.setAccountStatus(username, statusBeforeDone(accounts[username]), false);
  };

  await store.upsertAccountsBatch(
    ['followed', 'unfollowed'].map((username) => ({
      username,
      displayName: username,
      avatarUrl: '',
      isVerified: false,
    })),
  );
  await store.recordUnfollowEvent('unfollowed');
  const before = (await store.readState()).accounts;

  for (const username of ['followed', 'unfollowed']) {
    await markDone(username);
    await undo(username);
  }
  const after = await store.readState();
  assert.deepEqual(after.accounts, before);
  assert.deepEqual(after.safety.followTimestamps, []);

  // An account that is still followed can go into the unfollow queue again.
  await store.queueAccountsBulk(['followed']);
  assert.equal((await store.readState()).accounts.followed.status, 'queued_unfollow');
});
