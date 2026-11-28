#!/usr/bin/env node
'use strict';

/**
 * Aether Host Agent
 * -----------------
 * A zero-dependency HTTP agent that runs on the machine you want to control.
 * The "Aether Control" Android app pairs with it using a token and talks to it
 * over your local network (same Wi-Fi / LAN).
 *
 *   node agent.js
 *   AETHER_PORT=7777 AETHER_BIND=0.0.0.0 node agent.js
 *
 * Endpoints (all require the X-Aether-Token header):
 *   GET  /api/health   -> { ok, host, platform, version }
 *   GET  /api/stats    -> CPU / memory / disk / uptime snapshot
 *   GET  /api/actions  -> the allow-listed action catalog
 *   POST /api/action   -> { "id": "media.playpause" }
 *
 * Security model: the agent never executes arbitrary shell input. It only runs
 * commands from the fixed catalog below, and only after a token check.
 */

const http = require('node:http');
const os = require('node:os');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const { exec } = require('node:child_process');

const VERSION = '2.0.0';
const PORT = Number(process.env.AETHER_PORT || 7777);
const BIND = process.env.AETHER_BIND || '0.0.0.0';
const CLOUD_URL = (process.env.AETHER_CLOUD_URL || '').replace(/\/$/, '');
const CLOUD_KEY = process.env.AETHER_CLOUD_KEY || '';
const TOKEN_FILE = path.join(__dirname, '.aether-token');
const STARTED = Date.now();

/* ------------------------------------------------------------------ token */

function loadToken() {
  if (process.env.AETHER_TOKEN) return process.env.AETHER_TOKEN.trim();
  try {
    const existing = fs.readFileSync(TOKEN_FILE, 'utf8').trim();
    if (existing) return existing;
  } catch (_) {
    /* first run */
  }
  const token = crypto.randomBytes(24).toString('hex');
  fs.writeFileSync(TOKEN_FILE, token + '\n', { mode: 0o600 });
  return token;
}

const TOKEN = loadToken();

function authorized(req) {
  const given = Buffer.from(String(req.headers['x-aether-token'] || ''));
  const expected = Buffer.from(TOKEN);
  return given.length === expected.length && crypto.timingSafeEqual(given, expected);
}

/* ------------------------------------------------------------------- stats */

function cpuTimes() {
  let idle = 0;
  let total = 0;
  for (const cpu of os.cpus()) {
    for (const value of Object.values(cpu.times)) total += value;
    idle += cpu.times.idle;
  }
  return { idle, total };
}

let previousCpu = cpuTimes();

function cpuPercent() {
  const now = cpuTimes();
  const totalDelta = now.total - previousCpu.total;
  const idleDelta = now.idle - previousCpu.idle;
  previousCpu = now;
  if (totalDelta <= 0) return 0;
  const used = (1 - idleDelta / totalDelta) * 100;
  return Math.max(0, Math.min(100, Math.round(used * 10) / 10));
}

function diskUsage() {
  if (process.platform === 'win32') return Promise.resolve(null);
  return new Promise((resolve) => {
    exec(`df -k "${os.homedir()}"`, { timeout: 5000 }, (err, stdout) => {
      if (err || !stdout) return resolve(null);
      const line = stdout.trim().split('\n').pop().split(/\s+/);
      const total = Number(line[1]) * 1024;
      const used = Number(line[2]) * 1024;
      if (!Number.isFinite(total) || !Number.isFinite(used)) return resolve(null);
      resolve({ total, used });
    });
  });
}

const pct = (used, total) =>
  total > 0 ? Math.round((used / total) * 1000) / 10 : 0;

async function snapshot() {
  const totalMem = os.totalmem();
  const freeMem = os.freemem();
  const usedMem = totalMem - freeMem;
  const disk = await diskUsage();
  const cpu = os.cpus();
  return {
    host: os.hostname(),
    platform: process.platform,
    arch: os.arch(),
    release: os.release(),
    uptime: os.uptime(),
    cpu: {
      percent: cpuPercent(),
      cores: cpu.length,
      model: cpu.length ? cpu[0].model.trim() : 'unknown',
      load: os.loadavg().map((n) => Math.round(n * 100) / 100),
    },
    memory: { total: totalMem, used: usedMem, percent: pct(usedMem, totalMem) },
    disk: disk
      ? { total: disk.total, used: disk.used, percent: pct(disk.used, disk.total) }
      : null,
    actions: catalog(),
    agent: {
      version: VERSION,
      pid: process.pid,
      startedAt: STARTED,
      pairedForMs: Date.now() - STARTED,
      relay: CLOUD_URL ? CLOUD_URL : null,
    },
  };
}

/* ----------------------------------------------------------------- actions */

function shell(command) {
  return new Promise((resolve) => {
    exec(command, { timeout: 10000, windowsHide: true }, (err, stdout, stderr) => {
      const output = `${stdout || ''}${stderr || ''}`.trim();
      if (err && !output) {
        return resolve({ ok: false, output: err.message });
      }
      resolve({ ok: true, output: output.slice(0, 6000) || 'Done.' });
    });
  });
}

/**
 * Clipboard reads kept in memory.
 *
 * This is a history of what Aether has read since the agent started, not an
 * OS-wide clipboard manager: no desktop exposes its full history to a plain
 * process without a resident daemon, and pretending otherwise would be a lie.
 */
const clipboardSeen = [];

async function readClipboard() {
  const action = ACTIONS['clipboard.get'];
  const command = action && action.command[process.platform];
  if (!command) return { ok: false, output: `Not supported on ${process.platform}.` };
  return shell(command);
}

const ACTIONS = {
  'sys.info': {
    label: 'Host summary',
    group: 'Insight',
    run: async () => {
      const s = await snapshot();
      return {
        ok: true,
        output: [
          `${s.host} · ${s.platform}/${s.arch}`,
          `Kernel      ${s.release}`,
          `CPU         ${s.cpu.cores} cores @ ${s.cpu.percent}%`,
          `Memory      ${s.memory.percent}% of ${fmtBytes(s.memory.total)}`,
          `Uptime      ${fmtDuration(s.uptime)}`,
        ].join('\n'),
      };
    },
  },
  'proc.top': {
    label: 'Top processes',
    group: 'Insight',
    command: {
      darwin: 'ps -Aceo pid,comm,%cpu,%mem -r | head -12',
      linux: 'ps -eo pid,comm,%cpu,%mem --sort=-%cpu | head -12',
      win32: 'tasklist /FO TABLE',
    },
  },
  'proc.kill': {
    label: 'End process',
    group: 'Processes',
    confirm: true,
    hidden: true,
    run: async (args) => {
      const pid = Number(args.pid);
      if (!Number.isInteger(pid) || pid <= 1) {
        return { ok: false, output: 'A pid above 1 is required.' };
      }
      if (pid === process.pid) {
        return { ok: false, output: 'Refusing to end the agent itself.' };
      }
      try {
        process.kill(pid, 'SIGTERM');
        return { ok: true, output: `Sent SIGTERM to pid ${pid}.` };
      } catch (error) {
        if (error.code === 'ESRCH') return { ok: false, output: `No process with pid ${pid}.` };
        return { ok: false, output: `Could not signal pid ${pid}: ${error.message}` };
      }
    },
  },
  'net.info': {
    label: 'Network interfaces',
    group: 'Insight',
    run: async () => {
      const lines = [];
      for (const [name, addrs] of Object.entries(os.networkInterfaces())) {
        for (const a of addrs || []) {
          if (a.family === 'IPv4') lines.push(`${name.padEnd(12)} ${a.address}`);
        }
      }
      return { ok: true, output: lines.join('\n') || 'No IPv4 interfaces.' };
    },
  },
  'media.playpause': {
    label: 'Play / pause',
    group: 'Media',
    command: {
      darwin: `osascript -e 'tell application "System Events" to key code 16'`,
      win32: 'powershell -NoProfile -Command "(New-Object -ComObject WScript.Shell).SendKeys([char]179)"',
      linux: 'playerctl play-pause',
    },
  },
  'media.next': {
    label: 'Next track',
    group: 'Media',
    command: {
      darwin: `osascript -e 'tell application "System Events" to key code 17'`,
      win32: 'powershell -NoProfile -Command "(New-Object -ComObject WScript.Shell).SendKeys([char]176)"',
      linux: 'playerctl next',
    },
  },
  'media.prev': {
    label: 'Previous track',
    group: 'Media',
    command: {
      darwin: `osascript -e 'tell application "System Events" to key code 18'`,
      win32: 'powershell -NoProfile -Command "(New-Object -ComObject WScript.Shell).SendKeys([char]177)"',
      linux: 'playerctl previous',
    },
  },
  'vol.up': {
    label: 'Volume up',
    group: 'Audio',
    command: {
      darwin: `osascript -e 'set volume output volume ((output volume of (get volume settings)) + 10)'`,
      win32: 'powershell -NoProfile -Command "(New-Object -ComObject WScript.Shell).SendKeys([char]175)"',
      linux: 'amixer -D pulse sset Master 10%+',
    },
  },
  'vol.down': {
    label: 'Volume down',
    group: 'Audio',
    command: {
      darwin: `osascript -e 'set volume output volume ((output volume of (get volume settings)) - 10)'`,
      win32: 'powershell -NoProfile -Command "(New-Object -ComObject WScript.Shell).SendKeys([char]174)"',
      linux: 'amixer -D pulse sset Master 10%-',
    },
  },
  'vol.mute': {
    label: 'Mute toggle',
    group: 'Audio',
    command: {
      darwin: `osascript -e 'set volume output muted (not (output muted of (get volume settings)))'`,
      win32: 'powershell -NoProfile -Command "(New-Object -ComObject WScript.Shell).SendKeys([char]173)"',
      linux: 'amixer -D pulse sset Master toggle',
    },
  },
  'sys.lock': {
    label: 'Lock screen',
    group: 'System',
    command: {
      darwin: 'pmset displaysleepnow',
      win32: 'rundll32.exe user32.dll,LockWorkStation',
      linux: 'loginctl lock-session || xdg-screensaver lock || true',
    },
  },
  'sys.sleep': {
    label: 'Sleep host',
    group: 'System',
    confirm: true,
    command: {
      darwin: 'pmset sleepnow',
      win32: 'rundll32.exe powrprof.dll,SetSuspendState 0,1,0',
      linux: 'systemctl suspend',
    },
  },
  'sys.battery': {
    label: 'Battery status',
    group: 'Insight',
    command: {
      darwin: 'pmset -g batt',
      linux:
        'upower -i $(upower -e | grep -i bat | head -1) 2>/dev/null || cat /sys/class/power_supply/BAT*/capacity 2>/dev/null || echo "No battery reported."',
      win32:
        'powershell -NoProfile -Command "Get-CimInstance Win32_Battery | Select-Object EstimatedChargeRemaining,BatteryStatus | Format-List"',
    },
  },
  'disk.usage': {
    label: 'Disk usage',
    group: 'Insight',
    command: {
      darwin: 'df -h',
      linux: 'df -h -x tmpfs -x devtmpfs',
      win32: 'wmic logicaldisk get caption,size,freespace',
    },
  },
  'net.ping': {
    label: 'Ping 1.1.1.1',
    group: 'Insight',
    command: {
      darwin: 'ping -c 4 1.1.1.1',
      linux: 'ping -c 4 1.1.1.1',
      win32: 'ping -n 4 1.1.1.1',
    },
  },
  'app.list': {
    label: 'Memory hogs',
    group: 'Insight',
    command: {
      darwin: 'ps -Aceo comm,%mem -m | head -12',
      linux: 'ps -eo comm,%mem --sort=-%mem | head -12',
      win32: 'tasklist /FO TABLE',
    },
  },
  'clipboard.get': {
    label: 'Read clipboard',
    group: 'Clipboard',
    command: {
      darwin: 'pbpaste',
      linux: 'xclip -o -selection clipboard 2>/dev/null || xsel -b 2>/dev/null || echo "Install xclip or xsel."',
      win32: 'powershell -NoProfile -Command "Get-Clipboard"',
    },
  },
  'clipboard.history': {
    label: 'Clipboard history',
    group: 'Clipboard',
    run: async () => {
      const current = await readClipboard();
      const raw = current.output && current.output !== 'Done.' ? current.output.trim() : '';
      // A missing clipboard tool prints a hint, which is not content.
      const text = /^Install xclip or xsel\.?$/i.test(raw) ? '' : raw;
      if (text && clipboardSeen[0] !== text) {
        clipboardSeen.unshift(text);
        clipboardSeen.splice(12);
      }
      if (!clipboardSeen.length) {
        return {
          ok: false,
          output:
            'Nothing read from the clipboard yet. Copy something, then run this again. ' +
            'On Linux the agent needs xclip or xsel installed.',
        };
      }
      return {
        ok: true,
        output: clipboardSeen
          .map((entry, index) => `${index + 1}. ${entry.replace(/\s+/g, ' ').slice(0, 240)}`)
          .join('\n'),
      };
    },
  },
  'files.list': {
    label: 'Home folder',
    group: 'Files',
    run: async () => {
      const home = os.homedir();
      try {
        const entries = await fs.promises.readdir(home, { withFileTypes: true });
        const rows = entries
          .sort(
            (a, b) =>
              Number(b.isDirectory()) - Number(a.isDirectory()) || a.name.localeCompare(b.name),
          )
          .slice(0, 40)
          .map((entry) => `${entry.isDirectory() ? 'dir ' : 'file'}  ${entry.name}`);
        return { ok: true, output: `${home}\n\n${rows.join('\n') || 'Empty folder.'}` };
      } catch (error) {
        return { ok: false, output: `Could not read ${home}: ${error.message}` };
      }
    },
  },
  'notify': {
    label: 'Send notification',
    group: 'System',
    command: {
      darwin: `osascript -e 'display notification "Ping from Aether Control" with title "Aether"'`,
      linux: 'notify-send "Aether" "Ping from Aether Control" 2>/dev/null || echo "notify-send is not installed."',
      win32: 'powershell -NoProfile -Command "[System.Windows.Forms.MessageBox]::Show(\'Ping from Aether Control\')"',
    },
  },
  'sys.reboot': {
    label: 'Reboot host',
    group: 'System',
    confirm: true,
    command: {
      darwin: `osascript -e 'tell app "System Events" to restart'`,
      linux: 'systemctl reboot',
      win32: 'shutdown /r /t 5',
    },
  },
};

function catalog() {
  // `hidden` actions need an argument only the app can supply (a pid), so they
  // are not offered as one-tap tiles.
  return Object.entries(ACTIONS).filter(([, a]) => !a.hidden).map(([id, a]) => ({
    id,
    label: a.label,
    group: a.group,
    confirm: Boolean(a.confirm),
  }));
}

async function runAction(id, args) {
  const action = ACTIONS[id];
  if (!action) return { ok: false, output: `Unknown action: ${id}` };
  if (typeof action.run === 'function') return action.run(args || {});
  const command = action.command[process.platform];
  if (!command) {
    return { ok: false, output: `Not supported on ${process.platform}.` };
  }
  return shell(command);
}

/* ---------------------------------------------------------------- helpers */

function fmtBytes(n) {
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let i = 0;
  let v = n;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i += 1;
  }
  return `${Math.round(v * 10) / 10} ${units[i]}`;
}

function fmtDuration(seconds) {
  const d = Math.floor(seconds / 86400);
  const h = Math.floor((seconds % 86400) / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  if (d > 0) return `${d}d ${h}h`;
  if (h > 0) return `${h}h ${m}m`;
  return `${m}m`;
}

function send(res, status, body) {
  const payload = JSON.stringify(body);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(payload),
    'Cache-Control': 'no-store',
  });
  res.end(payload);
}

function readJson(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > 64 * 1024) {
        reject(new Error('Body too large'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      if (!chunks.length) return resolve({});
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')));
      } catch (err) {
        reject(new Error('Invalid JSON body'));
      }
    });
    req.on('error', reject);
  });
}

/* ------------------------------------------------------------------ server */

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`);

  if (req.method === 'GET' && url.pathname === '/') {
    return send(res, 200, {
      name: 'Aether Host Agent',
      version: VERSION,
      hint: 'Pair with the Aether Control app using the token printed at startup.',
    });
  }

  if (!authorized(req)) {
    return send(res, 401, { ok: false, error: 'Invalid or missing X-Aether-Token.' });
  }

  try {
    if (req.method === 'GET' && url.pathname === '/api/health') {
      return send(res, 200, {
        ok: true,
        host: os.hostname(),
        platform: process.platform,
        version: VERSION,
      });
    }

    if (req.method === 'GET' && url.pathname === '/api/stats') {
      return send(res, 200, { ok: true, stats: await snapshot() });
    }

    if (req.method === 'GET' && url.pathname === '/api/actions') {
      return send(res, 200, { ok: true, actions: catalog() });
    }

    if (req.method === 'POST' && url.pathname === '/api/action') {
      const body = await readJson(req);
      if (!body.id || typeof body.id !== 'string') {
        return send(res, 400, { ok: false, error: 'Missing action id.' });
      }
      const result = await runAction(body.id, body.args || {});
      return send(res, 200, { ok: result.ok, output: result.output, id: body.id });
    }

    return send(res, 404, { ok: false, error: 'Not found.' });
  } catch (err) {
    return send(res, 400, { ok: false, error: err.message });
  }
});

function lanAddresses() {
  const out = [];
  for (const addrs of Object.values(os.networkInterfaces())) {
    for (const a of addrs || []) {
      if (a.family === 'IPv4' && !a.internal) out.push(a.address);
    }
  }
  return out;
}

server.listen(PORT, BIND, () => {
  const lines = [
    '',
    '  Aether Host Agent ' + VERSION,
    '  ─────────────────────────────────────────────',
    '  Listening on   ' + BIND + ':' + PORT,
    '  Pairing token  ' + TOKEN,
    '  Reachable at   ' + lanAddresses().map((ip) => `http://${ip}:${PORT}`).join('  '),
  ];
  if (CLOUD_URL) {
    lines.push('  Cloud relay    ' + CLOUD_URL);
    lines.push('                 polling every 2s — reachable from anywhere');
  }
  lines.push(
    '',
    '  Enter the address and token above in the Aether Control app,',
    '  or use the Cloud relay URL in the web panel.',
    '  Keep this terminal running while you use the app.',
    '',
  );
  console.log(lines.join('\n'));
  if (CLOUD_URL && CLOUD_KEY) startRelay();
});

/* ------------------------------------------------------------- relay mode */

/**
 * Outbound-only connection to the Cloudflare relay. The agent dials out, so it
 * works behind NAT and CGNAT with no port forwarding and no public address.
 */
async function startRelay() {
  let deviceToken = '';
  let warned = false;

  async function register() {
    const response = await fetch(`${CLOUD_URL}/api/agent/register`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({
        workspaceKey: CLOUD_KEY,
        name: os.hostname(),
        platform: process.platform,
        arch: os.arch(),
      }),
    });
    if (!response.ok) {
      throw new Error(`register failed (${response.status}) — check AETHER_CLOUD_KEY`);
    }
    const body = await response.json();
    deviceToken = body.deviceToken;
    console.log(`  Relay paired   device ${body.deviceId} → workspace ${body.workspace.name}`);
  }

  async function tick() {
    try {
      if (!deviceToken) await register();
      const stats = await snapshot();
      const response = await fetch(`${CLOUD_URL}/api/agent/poll`, {
        method: 'POST',
        headers: { 'content-type': 'application/json', 'x-aether-device': deviceToken },
        body: JSON.stringify({ stats }),
      });
      if (response.status === 401) {
        deviceToken = '';
        throw new Error('device token rejected, re-registering');
      }
      if (!response.ok) throw new Error(`poll failed (${response.status})`);
      warned = false;

      const body = await response.json();
      for (const command of body.commands || []) {
        const result = await runAction(command.action, command.args || {});
        await fetch(`${CLOUD_URL}/api/agent/result`, {
          method: 'POST',
          headers: { 'content-type': 'application/json', 'x-aether-device': deviceToken },
          body: JSON.stringify({ commandId: command.id, ok: result.ok, output: result.output }),
        });
      }
    } catch (error) {
      if (!warned) {
        console.error(`  Relay error    ${error.message}`);
        warned = true;
      }
      deviceToken = '';
    }
  }

  await tick();
  setInterval(tick, 2000);
}

process.on('SIGINT', () => {
  console.log('\nAether agent stopped.');
  server.close(() => process.exit(0));
});
