# Aether 2.0

Two Android apps, a Cloudflare-hosted control panel, and a host agent that ties them
together.

| Piece | Where | What it is |
| --- | --- | --- |
| **Aether AI** | `artifacts/aether-ai-debug.apk` | Chat client for OpenAI, Claude, Gemini, OpenRouter or a local model. Conversations, markdown, code blocks, streaming. |
| **Aether Control** | `artifacts/aether-control-debug.apk` | Five-tab control panel for your PC — local network **or** through the cloud relay. |
| **Web panel** | `https://aether-control-cloud-2lt50m-preview.freebuff.site` | The same control surface in a browser, hosted on Cloudflare, with its own backend and API keys. |
| **Host agent** | `host-agent/agent.js` | Zero-dependency Node server that executes the fixed action catalog. |

---

## The cloud part

The web panel is a Cloudflare Worker plus a D1 database. It is not a static mock — it
stores workspaces, devices and command history, and it relays commands to your machine.

**How the relay works.** The agent dials *out* to the Worker every 2 seconds. The Worker
queues commands for that device; the agent picks them up, runs them, and posts the
result back. Nothing listens on your router, so this works behind CGNAT and on mobile
data with no port forwarding and no public IP.

### Using it

1. Open the panel URL above.
2. Create a workspace (or unlock one with an existing key). **The API key is shown once** —
   copy it, then paste it back on the Keys page whenever you need it.
3. On the machine you want to control:

```bash
cd host-agent
AETHER_CLOUD_URL=https://aether-control-cloud-2lt50m-preview.freebuff.site \
AETHER_CLOUD_KEY=aeth_your_key_here \
node agent.js
```

The machine appears in the panel within a couple of seconds. Click an action and it runs.

### Backend API

All user routes need `X-Aether-Key: aeth_…`. Agent routes need `X-Aether-Device`.

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/api/workspaces` | Create a workspace, returns the key once |
| `GET` | `/api/me` | Workspace + devices |
| `GET` | `/api/devices` | Fleet with live stats |
| `POST` | `/api/devices/:id/command` | Queue an action |
| `GET` | `/api/commands` | Recent commands and results |
| `POST` | `/api/workspaces/rotate-key` | New key, old one dies instantly |
| `DELETE` | `/api/devices/:id` | Unpair a machine |
| `POST` | `/api/agent/register` | Agent handshake |
| `POST` | `/api/agent/poll` | Agent pushes stats, receives commands |
| `POST` | `/api/agent/result` | Agent reports the outcome |

Keys are stored as SHA-256 hashes; the raw value only ever lives in your browser. Every
action id is validated against `^[a-z0-9]+(\.[a-z0-9]+){1,2}$`, and the agent only runs
ids that exist in its own catalog — a stolen key cannot become a shell.

---

## Aether AI

### Model access

| Provider | Key from | Default model |
| --- | --- | --- |
| OpenAI | platform.openai.com | `gpt-4o` |
| Anthropic | console.anthropic.com | `claude-sonnet-4-5` |
| Google Gemini | aistudio.google.com | `gemini-2.5-flash` |
| OpenRouter | openrouter.ai | `anthropic/claude-sonnet-4.5` |
| Local | none | `llama3.2` via Ollama / LM Studio |

No one can hand-build a model that beats Claude — that is a frontier lab and a datacentre.
What this app gives you is the strongest available model, chosen by you, in a faster and
better-looking client.

### Features

- **Agent skills** — ten specialised modes that each rewrite the system prompt for that chat:
  Code Agent, Debugger, Research, Game Design, Balance Tuner, Writing Editor, Data Analyst,
  Security Reviewer, Product Spec and Art Director. Pick one from the sparkle button in the
  chat header; the agent stays bound to that conversation.
- **Search** across conversation titles and previews.
- **Share** any reply out to another app.
- **Multiple conversations**, saved on device, with titles, previews and timestamps.
- **Streaming** replies with a stop button, or one-shot mode if you prefer.
- **Markdown**: headings, bullets, inline code, and fenced code blocks with a copy button.
- **Regenerate** any reply; **copy** any message.
- **Temperature** slider, **max tokens** stepper, editable **system prompt**.
- **Model presets** per provider plus a free-text model id.
- **Five accent themes**, animation toggle, haptics toggle.
- Live **token estimate** and **response time**.
- Provider-specific errors (401, 404, 429, 5xx) in plain language.

### Design

Space Grotesk and JetBrains Mono are bundled, so nothing looks like default Material.
The background is a Canvas-drawn aurora that drifts on a 26-second cycle over a faint
engineering grid. Message bubbles spring in, the send button morphs into a stop button,
assistant replies arrive behind a blinking caret and three phase-shifted typing dots,
and settings use hand-built sliders, switches and steppers rather than the stock widgets.

---

## Aether Control

Five tabs behind one animated navigation bar:

- **Overview** — three animated 270° gauges (CPU, memory, disk), a glowing CPU sparkline,
  uptime, load average, and quick actions.
- **Processes** — the top CPU consumers with per-process bars.
- **Media** — transport controls and volume, mapped to `playerctl` / AppleScript / media keys.
- **Actions** — the whole catalog, grouped, with a confirmation step for destructive ones.
- **Settings** — local vs cloud pairing, device picker, accent themes, command history.

Pairing is either:

- **Local network** — agent address + the token it prints (`http://192.168.1.20:7777`).
- **Cloud relay** — the workspace API key from the web panel. Works from anywhere.

### Agent actions

`sys.info`, `proc.top`, `net.info`, `disk.usage`, `net.ping`, `app.list`, `sys.battery`,
`clipboard.get`, `media.playpause`, `media.next`, `media.prev`, `vol.up`, `vol.down`,
`vol.mute`, `sys.lock`, `sys.sleep`*, `sys.reboot`*, `notify`.

\* asks for confirmation in the UI.

Local mode: `node agent.js` — prints the pairing token and LAN addresses.
Cloud mode: set `AETHER_CLOUD_URL` and `AETHER_CLOUD_KEY`, or leave them unset for local only.
Other settings: `AETHER_PORT`, `AETHER_BIND`, `AETHER_TOKEN`.

---

## Rebuilding

Needs JDK 17 and Android SDK platform 34 / build-tools 34.0.0. Point Gradle at the SDK in
`android/local.properties`:

```properties
sdk.dir=/path/to/android-sdk
```

```bash
cd android
./gradlew :ai:assembleDebug :control:assembleDebug
```

Outputs land in `android/{ai,control}/build/outputs/apk/debug/`. The copies in `artifacts/`
exist because Gradle's `build/` folders are gitignored.

Redeploying the web panel:

```bash
node web/scripts/smoke.mjs https://your-site.freebuff.site     # API contract
node web/scripts/relay-e2e.mjs https://your-site.freebuff.site  # real agent round-trip
```

## Layout

```
android/
  ai/       ChatViewModel, data/{ChatClient,Settings,Conversation}, ui/{ChatScreen,SettingsScreen,Markdown,Design,Theme}
  control/  ControlViewModel, net/{HostApi,RelayApi}, ui/{ControlScreen,Pages,ControlDesign,Design,Theme}
host-agent/agent.js          local server + cloud relay loop
web/
  src/worker.js              Worker: D1, API keys, relay endpoints
  public/{index.html,styles.css,app.js}
  scripts/{smoke.mjs,relay-e2e.mjs}
artifacts/                   built APKs
```

## Live data only

Nothing in this project ships placeholder or sample data.

- The control app renders only what `host-agent/agent.js` reports: CPU, memory, disk, uptime,
  processes and the action catalog all come from the machine itself. When nothing is connected
  you get a pairing screen, not fake numbers.
- The web panel has **no local copy of the action list**. It renders whatever catalog the agent
  last reported; until a machine checks in, it says so.
- The agent skill packs are prompts, not results — they change model behaviour and never
  fabricate output.
- The two test scripts delete their own workspace when they finish, so the database is left the
  way they found it.

## Device-safety pass

None of the Android UI runs in this environment, so the layout was reviewed against the
constraints a real phone imposes — small widths, large font scales, the keyboard, insets,
and the back gesture. What that pass changed:

- **Settings inputs.** The field holder was `weight(1f).height(0.dp)` for single-line fields,
  which forces the text field to zero height. It is now `heightIn(min = …)` only for the
  multiline system prompt, so every input renders at its natural height.
- **Gauges.** Three 98dp rings needed 294dp but a 320dp phone only offers ~252dp inside the
  card. They now take `weight(1f)` each and the ring fills its column with `aspectRatio(1f)`.
- **Action grids.** Fixed 150/158dp tiles silently collapsed to one per row on narrow screens.
  Actions are chunked into rows of two with `weight(1f)` cells.
- **Result sheet.** A hard `height(320.dp)` body clipped in landscape; the sheet is now 90%
  of the screen with the body taking the remaining space.
- **Keyboard.** The settings and pairing screens consume `WindowInsets.safeDrawing`
  (system bars ∪ IME), so fields scroll above the keyboard instead of under it. The composer no
  longer double-pads its bottom edge.
- **Insets.** `safeDrawing` replaces the stacked status/navigation padding, which was adding a
  spare navigation-bar height above the keyboard.
- **System icons.** `enableEdgeToEdge` defaults to light icons in light mode, which would be
  invisible on this near-black UI. Both activities force `SystemBarStyle.dark`.
- **Back gesture.** There was no `BackHandler`, so back exited the app from inside an open
  sheet. Back now closes settings, then agents, then history; in the control app it returns to
  Overview before leaving.
- **Font scale.** Primary and ghost buttons were fixed at 48/44dp and clipped their label at a
  2× font scale; they now use `heightIn(min = …)` plus vertical padding.
- **Long strings.** Hostnames, process names, action ids and nav labels had `maxLines = 1` with
  no ellipsis, which clips mid-glyph. They ellipsise now, and metric rows give the value the
  space instead of pushing it off-screen.
- **Rotation.** The chat draft is `rememberSaveable`, so a half-typed message survives it.

## What was actually verified

- **Relay end to end with the real agent.** `web/scripts/relay-e2e.mjs` created a workspace,
  started `host-agent/agent.js` against the live Worker, confirmed registration, confirmed
  real CPU/memory stats arrived in D1, queued `sys.info`, and confirmed the agent executed it
  and reported a genuine host summary back. All 7 checks passed.
- **API contract.** `web/scripts/smoke.mjs` — 16 checks, including 401s for missing and bogus
  keys, rejection of a non-catalog action (`rm -rf /`), the full command lifecycle, and
  self-cleanup of the test workspace.
- **Agent relay.** `web/scripts/relay-e2e.mjs` — 8 checks: real agent registration over the
  relay, live stats in D1, command execution and result, then cleanup.
- **Both APKs build.** `BUILD SUCCESSFUL`, `aapt2` reports v2.0, SDK 26–34, `INTERNET`.
- **Compilation of every layout change** above, on both modules.
- **Web panel rendered and inspected** in a browser at desktop and phone widths. This caught
  and fixed a real bug: the modal's `display: grid` overrode `[hidden]`, leaving an empty
  dimming overlay on top of every page.

Not verified: neither Android app has been run on a device or emulator — there is no Android
device in this environment. Compilation is confirmed on both modules, but on-device layout,
the aurora animation timing and the LAN pairing flow are unseen. Tell me what breaks on your
phone and I will fix it.
