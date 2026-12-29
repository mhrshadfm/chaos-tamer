import assert from 'node:assert/strict';
import test from 'node:test';
import { openUnfollowSession } from './helpers/unfollow-page.mjs';

test('auto-unfollow: Profile Fallback takes the longer break after a full batch', async () => {
  const accounts = Array.from({ length: 14 }, (_, i) => `account${String(i + 1).padStart(2, '0')}`);
  const session = await openUnfollowSession({ accounts });
  try {
    await session.load('/account01/');
    session.engine.start();
    assert.ok(await session.run(3 * 3_600_000, () => session.unfollows.length === 14));

    const gapsSec = session.unfollows.slice(1).map((at, i) => (at - session.unfollows[i]) / 1000);
    assert.ok(gapsSec.every((gap) => gap >= 28), `a wait was too short: ${gapsSec.join(', ')}`);
    // Defaults: a break of 5-8 minutes after every 12 unfollows.
    assert.ok(gapsSec[11] >= 300, `only ${gapsSec[11]}s between the 12th and 13th unfollow`);
    assert.ok(gapsSec[12] < 100, 'the count starts over after the break');
  } finally {
    await session.close();
  }
});

test('auto-unfollow: reloading the page and pressing Resume does not skip the wait', async () => {
  const session = await openUnfollowSession({ accounts: ['first', 'second'] });
  try {
    await session.load('/first/');
    session.engine.start();
    assert.ok(await session.run(60_000, () => session.unfollows.length === 1));
    await session.run(5_000);

    await session.load('/first/');
    assert.equal((await session.state()).runner.state, 'paused');
    session.engine.resume();
    assert.ok(await session.run(600_000, () => session.unfollows.length === 2));
    const waitSec = (session.unfollows[1] - session.unfollows[0]) / 1000;
    assert.ok(waitSec >= 28, `next unfollow came after ${waitSec}s, the shortest wait is 28s`);
  } finally {
    await session.close();
  }
});
