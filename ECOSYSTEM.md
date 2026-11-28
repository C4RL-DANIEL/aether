# The Aether ecosystem engine

Any app can plug into an Aether workspace by declaring what it can do. There is no SDK to
compile against, no port to open, no webhook to expose and no OAuth dance — an app dials out to
the relay and asks "anything for me?" every couple of seconds.

```
   app ──register(manifest)──▶ relay ──▶ D1
   app ──poll──────────────▶ relay ──▶ [job, job]
   app ◀────────────────────┘
   app ──result────────────▶ relay ──▶ D1 ──▶ panel
   panel ──invoke(app, action)──▶ relay
```

Because the connection is outbound, an app behind a home router, a phone, a container or a
cloud function all look the same to the relay. This is the same mechanism the PC agent uses.

## 1. The manifest

```json
{
  "slug": "notes",
  "name": "Notes",
  "description": "A note store on this machine",
  "version": "1.0.0",
  "actions": [
    { "id": "notes.list",   "label": "List notes",   "input": {} },
    { "id": "notes.add",    "label": "Add note",     "input": { "text": "string" } },
    { "id": "notes.search", "label": "Search notes", "input": { "query": "string" } }
  ]
}
```

| Field | Rules |
| --- | --- |
| `slug` | 2–32 chars, `a-z 0-9 -`. Unique per workspace; re-registering the same slug rotates its token. |
| `actions[].id` | `ns.verb` shape, 1–64 actions. The relay refuses to invoke anything not declared here. |
| `description` | ≤ 280 chars, shown in the panel. |
| `input` | Free-form documentation of the expected object; the panel renders the action as a button. |

Registration answers with an `appToken` that is stored only as a SHA-256 hash. The workspace
key can always be used to re-register and rotate it.

## 2. Wiring an app

```js
import { createApp } from './sdk/node/aether-app.mjs';

const app = await createApp({
  url: process.env.AETHER_CLOUD_URL,
  key: process.env.AETHER_CLOUD_KEY,     // workspace API key
  manifest,
  handlers: {
    'notes.list': async () => ({ output: 'two notes' }),
    'notes.add': async (input) => ({ output: `saved ${input.text}` }),
  },
});
```

The SDK registers, polls, dispatches, posts results and retries on a dropped connection.
`stop()` shuts it down. Every handler returns `{ ok, output }`; a thrown error is reported to the
panel as a failed job with the message, never a hung one.

A complete working example lives in [`examples/notes-app/app.mjs`](examples/notes-app/app.mjs) —
run it and its three actions appear in the panel's Apps view.

## 3. API

All routes take the workspace key in `X-Aether-Key`, except the two app routes, which take the
app token in `X-Aether-App`.

| Route | Purpose |
| --- | --- |
| `POST /api/apps/register` | Register or update a manifest. Returns `{ appId, appToken }`. |
| `POST /api/apps/poll` | App side. Returns queued jobs, marks them `running`. Also the heartbeat: an app is `online` for 20 s after its last poll. |
| `POST /api/apps/result` | App side. `{ jobId, ok, output }`. |
| `GET /api/apps` | Apps with their manifest, version and online state. |
| `POST /api/apps/:id/invoke` | `{ action, input }` → `{ job: { id, status } }`. Refuses undeclared actions. |
| `GET /api/apps/jobs?app=&limit=` | Job history with outputs. |
| `DELETE /api/apps/:id` | Unregister an app and its jobs. |

## 4. Isolation

- Every row is scoped by `workspace_id`; another workspace's key gets `404` on your app id, not
  `403`, so ids are not even confirmed to exist.
- App tokens are per-app and hashed; they can poll and post results but cannot read the
  workspace, list devices or invoke other apps.
- Deleting a workspace deletes its apps, jobs, devices and commands.
- Job output is capped at 12 KB, input at 8 KB, manifests at 40 KB.

## 5. What "seamless" means here

A new app needs three things to appear in the panel with working buttons: a slug, a list of
actions, and a handler map. No panel change, no relay change, no redeploy. The panel reads the
manifest and draws whatever the app declared — which is why the Notes app's buttons exist without
a single line of panel code knowing what notes are.

## 6. Verified

`web/scripts/ecosystem-e2e.mjs` runs the real example app against a live relay: registration,
online state, manifest exposure, invocation, execution, output round-trip, refusal of an
undeclared action, rejection of a bad app token, cross-workspace isolation and cleanup — 13/13.
