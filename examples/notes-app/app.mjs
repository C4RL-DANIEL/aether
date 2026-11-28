#!/usr/bin/env node
/**
 * A real second app for the Aether ecosystem: a local note store.
 *
 *   AETHER_CLOUD_URL=https://your-relay.freebuff.site \
 *   AETHER_CLOUD_KEY=aeth_… \
 *   node examples/notes-app/app.mjs
 *
 * It registers three actions with the relay and answers them from a JSON file
 * on this machine. Nothing about it is special-cased in the relay or the panel:
 * it is just a manifest plus handlers, which is the whole point of the engine.
 */

import { readFile, writeFile } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createApp } from '../../sdk/node/aether-app.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const STORE = join(here, 'notes.json');

async function load() {
  try {
    return JSON.parse(await readFile(STORE, 'utf8'));
  } catch {
    return [];
  }
}

async function save(notes) {
  await writeFile(STORE, JSON.stringify(notes, null, 2));
}

const manifest = {
  slug: 'notes',
  name: 'Notes',
  description: 'A note store that lives on this machine. Proof that a second app can plug into the relay.',
  version: '1.0.0',
  actions: [
    { id: 'notes.list', label: 'List notes', input: {} },
    { id: 'notes.add', label: 'Add note', input: { text: 'string' } },
    { id: 'notes.search', label: 'Search notes', input: { query: 'string' } },
  ],
};

const handlers = {
  'notes.list': async () => {
    const notes = await load();
    if (!notes.length) return { ok: true, output: 'No notes yet.' };
    const body = notes
      .map((note, index) => `${String(index + 1).padStart(2)}. ${note.text}  (${note.at})`)
      .join('\n');
    return { ok: true, output: body };
  },

  'notes.add': async (input) => {
    const text = String(input.text || '').trim();
    if (!text) return { ok: false, output: 'notes.add needs a "text" field.' };
    const notes = await load();
    notes.unshift({ text, at: new Date().toISOString() });
    await save(notes.slice(0, 500));
    return { ok: true, output: `Saved. ${notes.length} note(s).` };
  },

  'notes.search': async (input) => {
    const query = String(input.query || '').toLowerCase();
    if (!query) return { ok: false, output: 'notes.search needs a "query" field.' };
    const hits = (await load()).filter((note) => note.text.toLowerCase().includes(query));
    return {
      ok: true,
      output: hits.length ? hits.map((note) => `- ${note.text}`).join('\n') : `No notes match "${query}".`,
    };
  },
};

const url = process.env.AETHER_CLOUD_URL;
const key = process.env.AETHER_CLOUD_KEY;

if (!url || !key) {
  console.error('Set AETHER_CLOUD_URL and AETHER_CLOUD_KEY (your workspace API key).');
  process.exit(1);
}

const app = await createApp({ url, key, manifest, handlers });
console.log(`  Notes app is live as "${app.slug}". Invoke notes.list from the panel.`);

process.on('SIGINT', () => {
  app.stop();
  process.exit(0);
});
