// One in-memory stand-in for the two bindings the Worker uses.
//
// `DB` is a real SQLite database (node:sqlite) behind the shape of a D1 binding,
// and `FILES` is an R2-shaped bucket, so the suites exercise real SQL and real
// request handling without a deployment, a network call or a dependency.
//
//   const h = createHarness({ ADMIN_TOKEN: 'adm' });
//   await h.call('/api/health', { method: 'GET' });
//   h.db.prepare('SELECT ...').get();
//
// Node 22+ (node:sqlite is built in).

import { DatabaseSync } from 'node:sqlite';
import worker from '../src/worker.js';

export function createHarness(envExtras = {}) {
  const db = new DatabaseSync(':memory:');

  const DB = {
    prepare(sql) {
      let args = [];
      const statement = {
        bind(...bound) {
          args = bound;
          return statement;
        },
        run: async () => ({ success: true, meta: db.prepare(sql).run(...args) }),
        first: async () => db.prepare(sql).get(...args) ?? null,
        all: async () => ({ results: db.prepare(sql).all(...args) }),
      };
      return statement;
    },
    batch: async (statements) => Promise.all(statements.map((s) => s.run())),
    exec: async (sql) => db.exec(sql),
  };

  // R2: objects keep their body and custom metadata, deletions are recorded.
  const objects = new Map();
  const deleted = [];
  const FILES = {
    async put(key, body, options = {}) {
      objects.set(key, { body: String(body), meta: options.customMetadata || {} });
    },
    async get(key) {
      return objects.get(key) || null;
    },
    async delete(key) {
      deleted.push(key);
      objects.delete(key);
    },
    async list({ prefix = '' } = {}) {
      return {
        objects: [...objects.keys()]
          .filter((key) => key.startsWith(prefix))
          .map((key) => ({ key, size: objects.get(key).body.length })),
      };
    },
  };

  // The hourly maintenance work runs through ctx.waitUntil; the harness holds
  // those promises so a test can await them before asserting.
  const pending = [];
  const ctx = { waitUntil: (promise) => pending.push(promise) };

  const env = {
    ASSETS: { fetch: async () => new Response('asset') },
    DB,
    FILES,
    ...envExtras,
  };

  const drain = async () => {
    while (pending.length) await Promise.all(pending.splice(0));
  };

  /** One request through the Worker, with any queued background work awaited. */
  async function call(path, { method = 'POST', headers = {}, body } = {}, override = env) {
    const response = await worker.fetch(
      new Request('https://relay.test' + path, {
        method,
        headers: { 'content-type': 'application/json', ...headers },
        body: body === undefined ? undefined : JSON.stringify(body),
      }),
      override,
      ctx,
    );
    await drain();
    let parsed = null;
    try {
      parsed = await response.json();
    } catch {
      // A non-JSON body is fine; the caller only needs status and headers.
    }
    return { status: response.status, body: parsed, retryAfter: response.headers.get('retry-after') };
  }

  return { db, objects, deleted, FILES, ctx, env, call, drain };
}
