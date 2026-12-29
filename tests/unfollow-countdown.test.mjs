import assert from 'node:assert/strict';
import test from 'node:test';
import { openUnfollowSession } from './helpers/unfollow-page.mjs';

const MINUTE = 60_000;

/** Unfollows two accounts and returns the minutes between them. */
async function minutesBetweenUnfollows({ hiddenTab, limits }) {
  const session = await openUnfollowSession({ accounts: ['first', 'second'], limits });
  try {
    await session.load('/first/');
    session.engine.start();
    assert.ok(await session.run(5 * MINUTE, () => session.unfollows.length === 1));
    // Chrome wakes the timers of a tab in the background only once a minute.
    session.clock.minTimerMs = hiddenTab ? MINUTE : 0;
    assert.ok(await session.run(100 * 60 * MINUTE, () => session.unfollows.length === 2));

    const countdown = session.messages
      .filter((msg) => msg.patch?.countdownSec > 0)
      .map((msg) => ({ at: msg.at, left: msg.patch.countdownSec }));
    for (let i = 1; i < countdown.length; i += 1) {
      const passedSec = (countdown[i].at - countdown[0].at) / 1000;
      assert.ok(
        Math.abs(countdown[0].left - passedSec - countdown[i].left) <= 1,
        `countdown shows ${countdown[i].left}s after ${passedSec}s of ${countdown[0].left}s`,
      );
    }
    return (session.unfollows[1] - session.unfollows[0]) / MINUTE;
  } finally {
    await session.close();
  }
}

test('auto-unfollow: the wait between two unfollows is not stretched in a background tab', async () => {
  const visible = await minutesBetweenUnfollows({ hiddenTab: false });
  assert.ok(visible * 60 >= 28 && visible * 60 <= 70, `${visible * 60}s in a visible tab`);
  const hidden = await minutesBetweenUnfollows({ hiddenTab: true });
  assert.ok(hidden * 60 >= 28 && hidden <= 10, `${hidden} minutes in a background tab`);
});

test('auto-unfollow: an hourly limit pauses for an hour in a background tab, not for days', async () => {
  const minutes = await minutesBetweenUnfollows({ hiddenTab: true, limits: { maxPerHour: 1 } });
  assert.ok(minutes >= 60, `the limit was lifted after only ${minutes} minutes`);
  assert.ok(minutes <= 70, `waited ${minutes} minutes`);
});
