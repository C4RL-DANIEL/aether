#!/usr/bin/env node
/**
 * End-to-end smoke test against a deployed Aether relay.
 *
 *   node web/scripts/smoke.mjs https://your-site.freebuff.site
 *
 * Prints PASS/FAIL per step and never prints secrets.
 */

const base = (process.argv[2] || '').replace(/\/$/, '');
if (!base) {
  console.error('usage: node web/scripts/smoke.mjs <base-url>');
  process.exit(2);
}

let failures = 0;

async function call(path, { method = 'GET', body, headers = {} } = {}) {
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
  return { status: response.status, data };
}

function check(label, ok, detail = '') {
  if (ok) {
    console.log(`PASS  ${label}`);
  } else {
    failures += 1;
    console.log(`FAIL  ${label}${detail ? ` — ${detail}` : ''}`);
  }
}

const health = await call('/api/health');
check('health', health.status === 200 && health.data.ok === true, JSON.stringify(health.data));
check('d1 attached', health.data.db === true, 'DB binding missing');

const created = await call('/api/workspaces', { method: 'POST', body: { name: 'Smoke Test' } });
check('create workspace', created.status === 201 && !!created.data.apiKey);
const apiKey = created.data.apiKey;
const user = { 'x-aether-key': apiKey };

const me = await call('/api/me', { headers: user });
check('read workspace', me.status === 200 && me.data.workspace.name === 'Smoke Test');

const anonymous = await call('/api/me');
check('rejects missing key', anonymous.status === 401);

const registered = await call('/api/agent/register', {
  method: 'POST',
  body: { workspaceKey: apiKey, name: 'smoke-host', platform: 'linux', arch: 'x64' },
});
check('register agent', registered.status === 201 && !!registered.data.deviceToken);
const device = { 'x-aether-device': registered.data.deviceToken };
const deviceId = registered.data.deviceId;

const poll = await call('/api/agent/poll', {
  method: 'POST',
  headers: device,
  body: {
    stats: {
      host: 'smoke-host',
      platform: 'linux',
      cpu: { percent: 12.5, cores: 4, load: [0.4, 0.3, 0.2] },
      memory: { total: 8589934592, used: 4294967296, percent: 50 },
      disk: { total: 100000000000, used: 40000000000, percent: 40 },
      uptime: 7200,
      actions: [{ id: 'sys.info', label: 'Host summary', group: 'Insight' }],
    },
  },
});
check('agent pushes stats', poll.status === 200 && poll.data.ok === true);

const fleet = await call('/api/devices', { headers: user });
const seen = fleet.data.devices && fleet.data.devices.find((d) => d.id === deviceId);
check('device visible to workspace', !!seen && seen.online === true, JSON.stringify(fleet.data));
check('stats round-trip', !!seen && seen.stats.cpu.percent === 12.5);

const badAction = await call(`/api/devices/${deviceId}/command`, {
  method: 'POST',
  headers: user,
  body: { action: 'rm -rf /' },
});
check('rejects non-catalog action', badAction.status === 400);

const queued = await call(`/api/devices/${deviceId}/command`, {
  method: 'POST',
  headers: user,
  body: { action: 'sys.info' },
});
check('queue command', queued.status === 201);

const picked = await call('/api/agent/poll', { method: 'POST', headers: device, body: {} });
const received = (picked.data.commands || []).find((c) => c.action === 'sys.info');
check('agent receives command', !!received);

const reported = await call('/api/agent/result', {
  method: 'POST',
  headers: device,
  body: { commandId: received ? received.id : 'none', ok: true, output: 'smoke output' },
});
check('agent reports result', reported.status === 200);

const history = await call('/api/commands', { headers: user });
const done = (history.data.commands || []).find((c) => c.status === 'done' && c.output === 'smoke output');
check('history shows completion', !!done);

const foreign = await call('/api/devices', { headers: { 'x-aether-key': 'aeth_deadbeef' } });
check('rejects bogus key', foreign.status === 401);

// Leave no phantom rows behind: the test workspace deletes itself.
const cleaned = await call('/api/workspaces', { method: 'DELETE', headers: user });
check('workspace cleaned up', cleaned.status === 200 && cleaned.data.ok === true);

console.log(failures === 0 ? '\nALL CHECKS PASSED' : `\n${failures} CHECK(S) FAILED`);
process.exit(failures === 0 ? 0 : 1);
