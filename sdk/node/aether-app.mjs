/**
 * Aether ecosystem SDK — build a capability provider in ~20 lines.
 *
 *   import { createApp } from '../../sdk/node/aether-app.mjs';
 *
 *   const app = await createApp({
 *     url: process.env.AETHER_CLOUD_URL,
 *     key: process.env.AETHER_CLOUD_KEY,      // workspace API key
 *     manifest: {
 *       slug: 'notes',
 *       name: 'Notes',
 *       description: 'A local note store',
 *       version: '1.0.0',
 *       actions: [
 *         { id: 'notes.list', label: 'List notes' },
 *         { id: 'notes.add', label: 'Add note', input: { text: 'string' } },
 *       ],
 *     },
 *     handlers: {
 *       'notes.list': async () => ({ output: '…' }),
 *       'notes.add': async (input) => ({ output: `added: ${input.text}` }),
 *     },
 *   });
 *
 * The app dials out to the relay and polls for work, so it never needs a public
 * address, an open port or an inbound webhook. Same model as the host agent.
 */

const VERSION = '1.0.0';

export async function createApp({
  url,
  key,
  manifest,
  handlers,
  pollMs = 1500,
  log = console,
  onError,
}) {
  if (!url) throw new Error('createApp: url is required');
  if (!key) throw new Error('createApp: key (workspace API key) is required');
  if (!manifest || !manifest.slug) throw new Error('createApp: manifest.slug is required');
  if (!handlers || !Object.keys(handlers).length) throw new Error('createApp: handlers is required');

  const base = url.replace(/\/$/, '');
  let token = '';
  let stopped = false;
  let timer = null;

  async function call(path, { method = 'POST', body, headers = {} } = {}) {
    const response = await fetch(base + path, {
      method,
      headers: { 'content-type': 'application/json', ...headers },
      body: body ? JSON.stringify(body) : undefined,
    });
    const text = await response.text();
    let data = {};
    try {
      data = text ? JSON.parse(text) : {};
    } catch {
      data = { raw: text.slice(0, 200) };
    }
    if (!response.ok) {
      const error = new Error(data.error || `relay answered ${response.status}`);
      error.status = response.status;
      throw error;
    }
    return data;
  }

  async function register() {
    const data = await call('/api/apps/register', {
      headers: { 'x-aether-key': key },
      body: { manifest: { ...manifest, sdk: VERSION } },
    });
    token = data.appToken;
    log.log(`  [aether] ${manifest.name} registered as ${data.slug} (${data.appId})`);
    return data;
  }

  async function tick() {
    if (stopped) return;
    try {
      if (!token) await register();
      const data = await call('/api/apps/poll', { headers: { 'x-aether-app': token } });

      for (const job of data.jobs || []) {
        const handler = handlers[job.action];
        let result;
        try {
          result = handler
            ? await handler(job.input || {}, job)
            : { ok: false, output: `No handler for ${job.action}` };
        } catch (error) {
          result = { ok: false, output: error.message || String(error) };
        }
        await call('/api/apps/result', {
          headers: { 'x-aether-app': token },
          body: { jobId: job.id, ok: result.ok !== false, output: String(result.output || '') },
        });
      }
    } catch (error) {
      if (error.status === 401) token = '';
      if (onError) onError(error);
      else log.error(`  [aether] ${error.message}`);
    } finally {
      if (!stopped) timer = setTimeout(tick, pollMs);
    }
  }

  const registration = await register();
  timer = setTimeout(tick, 0);

  return {
    appId: registration.appId,
    slug: registration.slug,
    stop() {
      stopped = true;
      if (timer) clearTimeout(timer);
    },
  };
}
