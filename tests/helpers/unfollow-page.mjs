import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';

/**
 * Runs src/content/autoUnfollow.ts against the real store (src/background/store.ts) on fake
 * Instagram profile pages, with a simulated clock: hours of waiting pass in milliseconds and
 * nothing touches the network. Every page load gets a fresh copy of the content script.
 */

const rootDir = resolve(dirname(fileURLToPath(import.meta.url)), '..', '..');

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

let loadCounter = 0;
function importFresh(code) {
  loadCounter += 1;
  const source = `${code}\n// load ${loadCounter}`;
  return import(`data:text/javascript;base64,${Buffer.from(source, 'utf8').toString('base64')}`);
}

const settle = () => new Promise((done) => setImmediate(done));

class FakeText {
  nodeType = 3;
  parentNode = null;
  constructor(value) {
    this.nodeValue = value;
  }
}

class FakeElement {
  nodeType = 1;
  parentNode = null;
  childNodes = [];
  attrs = new Map();
  onClick = null;
  constructor(tag, attrs = {}, children = []) {
    this.tagName = tag.toUpperCase();
    for (const [name, value] of Object.entries(attrs)) this.attrs.set(name, value);
    for (const child of children) this.append(typeof child === 'string' ? new FakeText(child) : child);
  }
  append(child) {
    child.parentNode = this;
    this.childNodes.push(child);
  }
  remove() {
    this.parentNode.childNodes = this.parentNode.childNodes.filter((node) => node !== this);
    this.parentNode = null;
  }
  get children() {
    return this.childNodes.filter((node) => node.nodeType === 1);
  }
  get parentElement() {
    return this.parentNode instanceof FakeElement ? this.parentNode : null;
  }
  get isConnected() {
    let node = this;
    while (node.parentNode) node = node.parentNode;
    return node === globalThis.document;
  }
  getAttribute(name) {
    return this.attrs.get(name) ?? null;
  }
  matches(selectors) {
    return selectors.split(',').some((selector) => {
      const parts = selector.trim().split(/\s+/);
      const [, tag, attr, value] = /^([\w-]*)(?:\[([\w-]+)(?:="([^"]*)")?\])?$/.exec(parts.pop());
      if (tag && this.tagName !== tag.toUpperCase()) return false;
      if (attr && (!this.attrs.has(attr) || (value !== undefined && this.attrs.get(attr) !== value))) return false;
      return parts.length === 0 || Boolean(this.parentElement?.closest(parts.join(' ')));
    });
  }
  closest(selectors) {
    let node = this;
    while (node && !node.matches(selectors)) node = node.parentElement;
    return node;
  }
  querySelectorAll(selectors) {
    return this.children.flatMap((child) => [
      ...(child.matches(selectors) ? [child] : []),
      ...child.querySelectorAll(selectors),
    ]);
  }
  querySelector(selectors) {
    return this.querySelectorAll(selectors)[0] ?? null;
  }
  getBoundingClientRect() {
    return { width: 200, height: 40, top: 0, left: 0, right: 200, bottom: 40 };
  }
  scrollIntoView() {}
  dispatchEvent(event) {
    if (event.type === 'click') this.onClick?.();
    return true;
  }
}

/**
 * @param accounts usernames, queued for unfollowing in this order
 * @param automationConfig overrides for the default waits and breaks
 * @param limits overrides for the "Old Page: Prune" limits
 * @param press what Instagram does when "Following" is pressed: `(page) => void`.
 *   Default: open the usual "Unfollow?" dialog, which unfollows when confirmed.
 */
export async function openUnfollowSession({ accounts, automationConfig, limits, press }) {
  const engineCode = await bundle('src/content/autoUnfollow.ts');
  const storeCode = await bundle('src/background/store.ts');

  const saved = {};
  for (const name of ['chrome', 'document', 'window', 'Node', 'HTMLElement', 'MouseEvent', 'performance']) {
    saved[name] = Object.getOwnPropertyDescriptor(globalThis, name);
  }
  const realDateNow = Date.now;
  const define = (name, value) =>
    Object.defineProperty(globalThis, name, { value, configurable: true, writable: true });

  // Simulated clock. `minTimerMs` imitates Chrome waking a hidden tab only once a minute.
  let now = 1_750_000_000_000;
  let timerId = 0;
  const timers = new Map();
  const clock = { minTimerMs: 0 };
  Date.now = () => now;
  define('performance', { now: () => now - 1_700_000_000_000 });
  const setTimer = (fn, ms = 0) => {
    timerId += 1;
    timers.set(timerId, { at: now + Math.max(0, ms, clock.minTimerMs), fn });
    return timerId;
  };

  const storage = {};
  define('chrome', {
    runtime: { id: 'test', sendMessage: (msg) => handleMessage(structuredClone(msg)) },
    storage: {
      local: {
        get: async (key) => (key in storage ? { [key]: structuredClone(storage[key]) } : {}),
        set: async (items) => void Object.assign(storage, structuredClone(items)),
      },
    },
  });
  define('Node', { TEXT_NODE: 3, ELEMENT_NODE: 1, DOCUMENT_POSITION_FOLLOWING: 4 });
  define('HTMLElement', FakeElement);
  define('MouseEvent', class { constructor(type) { this.type = type; } });

  const store = await importFresh(storeCode);
  const session = {
    clock,
    messages: [],
    /** When each unfollow really happened on Instagram (simulated clock). */
    unfollows: [],
    engine: null,
    page: null,
    now: () => now,
    state: () => store.readState(),
  };

  async function handleMessage(msg) {
    session.messages.push({ at: now, ...msg });
    switch (msg.type) {
      case 'GET_STATE':
        return { ok: true, state: await store.readState() };
      case 'RUNNER_STATE_PATCH':
        return { ok: true, state: await store.patchRunnerState(msg.patch) };
      case 'AUTO_UNFOLLOW_COMMITTED':
        return store.recordUnfollowEvent(msg.username);
      case 'SET_ACCOUNT_STATUS':
        return store.setAccountStatus(msg.username, msg.status, msg.recordTimestamp);
      default:
        throw new Error(`Unexpected message ${msg.type}`);
    }
  }

  const following = new Set(accounts);
  const tabStorage = new Map();
  let nextUrl = null;

  /** Loads a page in the tab, like a reload or a click on a link does. */
  session.load = async (pathname) => {
    session.engine?.reportInterruptedByNavigation();
    session.engine?.teardown();
    timers.clear();

    const username = pathname.split('/')[1];
    const label = new FakeText(following.has(username) ? 'Following' : 'Follow');
    const button = new FakeElement('button');
    button.append(label);
    const body = new FakeElement('body', {}, [
      new FakeElement('main', {}, [new FakeElement('header', {}, [button])]),
    ]);
    const html = new FakeElement('html', {}, [body]);
    const doc = {
      nodeType: 9,
      parentNode: null,
      body,
      documentElement: html,
      querySelectorAll: (selectors) => html.querySelectorAll(selectors),
      querySelector: (selectors) => html.querySelector(selectors),
    };
    html.parentNode = doc;
    const page = {
      username,
      later: setTimer,
      unfollow: () => {
        if (!following.delete(username)) return;
        session.unfollows.push(now);
        label.nodeValue = 'Follow';
      },
      openDialog: (onConfirm) => {
        const confirm = new FakeElement('button', {}, ['Unfollow']);
        const dialog = new FakeElement('div', { role: 'dialog' }, [confirm]);
        confirm.onClick = () => onConfirm(dialog);
        body.append(dialog);
      },
    };
    button.onClick = () => {
      if (!following.has(username)) return;
      if (press) {
        press(page);
        return;
      }
      page.openDialog((dialog) => {
        dialog.remove();
        page.unfollow();
      });
    };

    define('document', doc);
    define('window', {
      location: {
        origin: 'https://www.instagram.com',
        pathname,
        assign: (url) => {
          nextUrl = new URL(url).pathname;
        },
      },
      sessionStorage: {
        getItem: (key) => tabStorage.get(key) ?? null,
        setItem: (key, value) => void tabStorage.set(key, String(value)),
        removeItem: (key) => void tabStorage.delete(key),
      },
      getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1', position: 'static', overflowY: 'visible' }),
      setTimeout: setTimer,
      clearTimeout: (id) => void timers.delete(id),
    });

    session.page = page;
    session.engine = (await importFresh(engineCode)).autoUnfollowEngine;
    session.engine.resumeProfileFallbackIfPending();
    await settle();
  };

  /** Lets simulated time pass until `done()` is true or `maxMs` is over; returns `done()`. */
  session.run = async (maxMs, done = () => false) => {
    const end = now + maxMs;
    await settle();
    while (!done()) {
      if (nextUrl) {
        const url = nextUrl;
        nextUrl = null;
        await session.load(url);
        continue;
      }
      let next = null;
      for (const [id, timer] of timers) {
        if (timer.at <= end && (!next || timer.at < next.at)) next = { id, ...timer };
      }
      if (!next) {
        now = end;
        break;
      }
      timers.delete(next.id);
      now = Math.max(now, next.at);
      next.fn();
      await settle();
    }
    return done();
  };

  session.close = async () => {
    session.engine?.teardown();
    await settle();
    Date.now = realDateNow;
    for (const [name, descriptor] of Object.entries(saved)) {
      if (descriptor) Object.defineProperty(globalThis, name, descriptor);
      else delete globalThis[name];
    }
  };

  for (const username of accounts) {
    await store.upsertAccountsBatch([{ username, displayName: username, avatarUrl: '', isVerified: false }]);
    now += 1;
  }
  await store.queueAccountsBulk(accounts);
  await store.updateSafetyLimits({ old_prune: limits }, { profileFallback: true, ...automationConfig });
  return session;
}
