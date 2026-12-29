import assert from 'node:assert/strict';
import { dirname, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';

const rootDir = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const STORAGE_KEY = 'chaos_tamer_state_v1';

async function bundle(relativePath) {
  const result = await build({
    entryPoints: [resolve(rootDir, relativePath)],
    bundle: true,
    write: false,
    format: 'esm',
    platform: 'browser',
    target: 'es2022',
  });
  return result.outputFiles[0].text;
}

const load = (code) =>
  import(`data:text/javascript;base64,${Buffer.from(`${code}\n// ${Math.random()}`).toString('base64')}`);

/** Starts the real service worker on top of `stored` and returns its listeners. */
async function startServiceWorker(stored) {
  const listeners = {};
  const event = (name) => ({ addListener: (fn) => void (listeners[name] = fn) });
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
  };
  await load(await bundle('src/background/index.ts'));
  return {
    fire: async (name, ...args) => {
      listeners[name](...args);
      await new Promise((done) => setTimeout(done, 20));
    },
    send: (msg) => new Promise((reply) => listeners.message(msg, {}, reply)),
  };
}

async function storedState({ runner, scraper, safety }) {
  const { createDefaultState } = await load(await bundle('src/lib/constants.ts'));
  const state = createDefaultState();
  Object.assign(state.runner, runner);
  Object.assign(state.scraper, scraper);
  Object.assign(state.safety, safety);
  return { [STORAGE_KEY]: state };
}

const BACKUP = { schemaVersion: 1, accounts: { natgeo: { status: 'following' } } };

for (const [name, args] of [
  ['startup', []],
  ['installed', [{ reason: 'update' }]],
]) {
  test(`background: a run that a restart cut off is shown as paused (${name})`, async () => {
    for (const runnerState of ['running', 'micro_break', 'cooldown_paused']) {
      const stored = await storedState({
        runner: { state: runnerState, countdownSec: 240, currentTarget: 'natgeo', sessionUnfollowedCount: 7 },
        scraper: { scrollState: 'scanning', extractedCount: 120 },
      });
      const worker = await startServiceWorker(stored);
      await worker.fire(name, ...args);

      const { runner, scraper } = stored[STORAGE_KEY];
      assert.equal(runner.state, 'paused');
      assert.equal(runner.countdownSec, 0);
      assert.equal(runner.sessionUnfollowedCount, 7);
      assert.equal(scraper.scrollState, 'paused');
      assert.equal(scraper.extractedCount, 120);

      const imported = await worker.send({ type: 'IMPORT_BACKUP', data: BACKUP, mode: 'merge' });
      assert.equal(imported.ok, true, imported.error);
    }
  });
}

test('background: a restart leaves an emergency stop and a finished scan alone', async () => {
  const stored = await storedState({
    runner: { state: 'circuit_tripped', statusText: 'Try again later' },
    scraper: { scrollState: 'completed', statusText: 'Done' },
    safety: { emergencyStopReason: 'Try again later' },
  });
  const before = structuredClone(stored);
  const worker = await startServiceWorker(stored);
  await worker.fire('startup');
  assert.deepEqual(stored, before);
});
