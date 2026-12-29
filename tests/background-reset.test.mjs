import assert from 'node:assert/strict';
import { dirname, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';

const rootDir = resolve(dirname(fileURLToPath(import.meta.url)), '..');

test('background: Reset All Data stops a running scan, so the list stays empty', async () => {
  const stored = {};
  const event = (name) => ({ addListener: (fn) => void (listeners[name] = fn) });
  const listeners = {};
  // Stands in for the content scripts of two Instagram tabs. The scan runs in the second one and
  // keeps saving accounts until it is told to stop.
  const running = { scan: true, unfollow: true };
  const tabs = [{ id: 1 }, { id: 2 }];
  globalThis.chrome = {
    alarms: { create: () => {}, onAlarm: event('alarm') },
    runtime: {
      onInstalled: event('installed'),
      onStartup: event('startup'),
      onMessage: event('message'),
    },
    storage: {
      local: {
        get: async (key) => (key in stored ? { [key]: structuredClone(stored[key]) } : {}),
        set: async (items) => void Object.assign(stored, structuredClone(items)),
      },
    },
    tabs: {
      query: async () => tabs,
      sendMessage: async (tabId, msg) => {
        if (tabId === 2 && msg.action === 'stop') {
          running[msg.type === 'CONTENT_SCRAPER_CONTROL' ? 'scan' : 'unfollow'] = false;
        }
        return { ok: true };
      },
    },
  };
  const { outputFiles } = await build({
    entryPoints: [resolve(rootDir, 'src/background/index.ts')],
    bundle: true,
    write: false,
    format: 'esm',
    platform: 'browser',
    target: 'es2022',
  });
  await import(`data:text/javascript;base64,${Buffer.from(outputFiles[0].text).toString('base64')}`);

  const send = (msg) => new Promise((reply) => listeners.message(msg, {}, reply));
  const scanStep = async (username) => {
    if (!running.scan) return;
    await send({
      type: 'UPSERT_ACCOUNTS_BATCH',
      accounts: [{ username, displayName: username, avatarUrl: '', isVerified: false }],
    });
  };

  await scanStep('natgeo');
  assert.deepEqual(Object.keys((await send({ type: 'GET_STATE' })).state.accounts), ['natgeo']);

  const reset = await send({ type: 'RESET_ALL_DATA' });
  assert.equal(reset.ok, true);
  await scanStep('nasa');
  assert.deepEqual(Object.keys((await send({ type: 'GET_STATE' })).state.accounts), []);
  assert.deepEqual(running, { scan: false, unfollow: false });

  // An emergency stop outlives a reset; otherwise the next run would start right after Instagram's warning.
  const reason = 'Instagram Action Blocked dialog detected.';
  await send({ type: 'TRIP_CIRCUIT_BREAKER', reason });
  const { state } = await send({ type: 'RESET_ALL_DATA' });
  assert.equal(state.safety.emergencyStopReason, reason);
  assert.equal(state.runner.state, 'circuit_tripped');
  assert.equal(state.runner.statusText, reason);
  assert.equal((await send({ type: 'RUNNER_COMMAND', action: 'start' })).ok, false);

  await send({ type: 'CLEAR_CIRCUIT_BREAKER' });
  const cleared = (await send({ type: 'RESET_ALL_DATA' })).state;
  assert.equal(cleared.safety.emergencyStopReason, undefined);
  assert.equal(cleared.runner.state, 'idle');
});
