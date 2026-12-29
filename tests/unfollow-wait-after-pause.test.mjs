import assert from 'node:assert/strict';
import test from 'node:test';
import { openUnfollowSession } from './helpers/unfollow-page.mjs';

for (const [name, interrupt] of [
  ['Pause then Resume', (engine) => [engine.pause(), engine.resume()]],
  ['Stop then Start', (engine) => [engine.stop(), engine.start()]],
]) {
  test(`auto-unfollow: ${name} right after an unfollow still waits before the next one`, async () => {
    const session = await openUnfollowSession({ accounts: ['first', 'second'] });
    try {
      await session.load('/first/');
      session.engine.start();
      // The confirm click has just gone through; the engine hasn't checked the button yet.
      assert.ok(await session.run(60_000, () => session.unfollows.length === 1));
      interrupt(session.engine);

      assert.ok(await session.run(600_000, () => session.unfollows.length === 2));
      const waitSec = (session.unfollows[1] - session.unfollows[0]) / 1000;
      assert.ok(waitSec >= 28, `next unfollow came after ${waitSec}s, the shortest wait is 28s`);
      assert.equal((await session.state()).safety.unfollowTimestamps.length, 1, 'the first one is counted');
    } finally {
      await session.close();
    }
  });
}
