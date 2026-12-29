import assert from 'node:assert/strict';
import test from 'node:test';
import { openUnfollowSession } from './helpers/unfollow-page.mjs';

/** Every unfollow that really happened must be in the 1h/24h history, exactly once. */
async function assertCounted(session) {
  const state = await session.state();
  assert.equal(session.unfollows.length, 1, 'the account was unfollowed on Instagram');
  assert.equal(state.accounts.first.status, 'unfollowed_migrate');
  assert.equal(state.safety.unfollowTimestamps.length, 1, 'unfollows counted towards the limits');
}

for (const action of ['pause', 'stop']) {
  test(`auto-unfollow: an unfollow without a confirmation dialog counts when ${action} follows at once`, async () => {
    const session = await openUnfollowSession({ accounts: ['first'], press: (page) => page.unfollow() });
    try {
      await session.load('/first/');
      session.engine.start();
      assert.ok(await session.run(60_000, () => session.unfollows.length === 1));
      session.engine[action]();
      await session.run(10_000);
      await assertCounted(session);
    } finally {
      await session.close();
    }
  });
}

test('auto-unfollow: an unfollow that Instagram finishes late counts after Resume', async () => {
  const session = await openUnfollowSession({
    accounts: ['first'],
    press: (page) =>
      page.openDialog((dialog) => {
        page.later(() => {
          dialog.remove();
          page.unfollow();
        }, 6_000);
      }),
  });
  try {
    await session.load('/first/');
    session.engine.start();
    await session.run(60_000);
    const { runner } = await session.state();
    assert.equal(runner.state, 'paused');
    assert.match(runner.statusText, /timed out/);

    session.engine.resume();
    await session.run(60_000);
    await assertCounted(session);
  } finally {
    await session.close();
  }
});

test('auto-unfollow: an account that was unfollowed somewhere else is not counted', async () => {
  const session = await openUnfollowSession({ accounts: ['first'] });
  try {
    await session.load('/first/');
    session.page.unfollow();
    session.engine.start();
    await session.run(60_000);
    const state = await session.state();
    assert.equal(state.accounts.first.status, 'unfollowed_migrate');
    assert.equal(state.safety.unfollowTimestamps.length, 0);
  } finally {
    await session.close();
  }
});
