// The setup command's browser step: a device code can be approved into a new
// workspace, an existing one (which gets a fresh key), or the sandbox, which is
// emptied on pair.
//   node web/test/device-approve.mjs
import { createHarness } from './harness.mjs';

const h = createHarness({ SIGNUP_TOKEN: 'code-1234', ADMIN_TOKEN: 'adm' });
const { db } = h;
const call = (path, opts) => h.call(path, opts);
const ip = (n) => ({ 'cf-connecting-ip': `7.7.7.${n}` });

const out = [];
const check = (label, ok, detail = '') => {
  out.push(ok);
  console.log((ok ? 'PASS ' : 'FAIL ') + label + (detail ? '  ' + detail : ''));
};

await call('/api/admin/audit', { method: 'GET', headers: { 'x-aether-admin': 'adm' } });
const account = await call('/api/accounts', { headers: { ...ip(1), 'x-aether-signup': 'code-1234' }, body: { name: 'Owner' } });
const ACC = { 'x-aether-account': account.body.accountKey };
check('account created', account.status === 201, `got ${account.status}`);

const laptop = await call('/api/accounts/workspaces', { headers: ACC, body: { name: 'Laptop' } });
const laptopKey = laptop.body.apiKey;

// 1. a code is easy to read out loud and comes with a URL
const code1 = await call('/api/device/code', { headers: ip(2), body: {} });
check('device code issued', code1.status === 201 && /^[0-9A-F]{6}$/.test(code1.body.userCode || ''), `got ${code1.status}`);
check('code URL points at the approval page', String(code1.body.verifyUrl).includes('/device?code='));

// 2. approving into an existing workspace rotates its key
const approved = await call('/api/device/approve', { headers: ACC, body: { userCode: code1.body.userCode, workspaceId: laptop.body.workspace.id } });
check('approve into an existing workspace', approved.status === 200 && approved.body.workspace.name === 'Laptop', JSON.stringify(approved.body).slice(0, 80));
check('approve hands back a key', /^aeth_[0-9a-f]{48}$/.test(approved.body.apiKey || ''));
const staleKey = await call('/api/devices', { method: 'GET', headers: { 'x-aether-key': laptopKey } });
check('the old workspace key stops working', staleKey.status === 401, `got ${staleKey.status}`);
const freshKey = await call('/api/devices', { method: 'GET', headers: { 'x-aether-key': approved.body.apiKey } });
check('the approved key works', freshKey.status === 200, `got ${freshKey.status}`);

// 3. the terminal gets the same key, once
const token = await call('/api/device/token', { body: { code: code1.body.code } });
check('terminal polls the approved key', token.body.workspaceKey === approved.body.apiKey, String(token.status));
const reuse = await call('/api/device/token', { body: { code: code1.body.code } });
check('a collected code cannot be polled again', reuse.status === 410, `got ${reuse.status}`);

// 4. no target named: a new workspace is minted, as before
const code2 = await call('/api/device/code', { headers: ip(3), body: {} });
const created = await call('/api/device/approve', { headers: ACC, body: { userCode: code2.body.userCode, name: 'Desktop' } });
check('approve creates a workspace when none is chosen', created.status === 200 && created.body.workspace.name === 'Desktop', String(created.status));
check('a used code cannot be approved again', (await call('/api/device/approve', { headers: ACC, body: { userCode: code2.body.userCode } })).status === 404);

// 5. the sandbox is emptied on pair and its clock restarts
const sandbox = await call('/api/sandbox', { headers: ACC, body: { name: 'Playground' } });
db.prepare("INSERT INTO devices (id, workspace_id, name, token_hash, created_at) VALUES (?, ?, 'leftover', 'lf1', 1)").run('e'.repeat(16), sandbox.body.workspace.id);
const code3 = await call('/api/device/code', { headers: ip(4), body: {} });
const paired = await call('/api/device/approve', { headers: ACC, body: { userCode: code3.body.userCode, sandbox: true } });
check('approve into the sandbox', paired.status === 200 && paired.body.workspace.sandbox === true, `got ${paired.status}`);
check('pairing emptied the sandbox', !db.prepare('SELECT id FROM devices WHERE workspace_id = ?').get(sandbox.body.workspace.id));
const row = db.prepare('SELECT expires_at FROM workspaces WHERE id = ?').get(sandbox.body.workspace.id);
check('pairing restarted the sandbox clock', Math.abs(row.expires_at - Date.now() - 86400000) < 60000);

// 6. a code never reaches someone else's workspace
const stranger = await call('/api/accounts', { headers: { ...ip(5), 'x-aether-signup': 'code-1234' }, body: { name: 'Stranger' } });
const code4 = await call('/api/device/code', { headers: ip(5), body: {} });
const theft = await call('/api/device/approve', {
  headers: { 'x-aether-account': stranger.body.accountKey },
  body: { userCode: code4.body.userCode, workspaceId: laptop.body.workspace.id },
});
check("another account cannot approve into that workspace", theft.status === 404, `got ${theft.status}`);
const noSandbox = await call('/api/device/approve', {
  headers: { 'x-aether-account': stranger.body.accountKey },
  body: { userCode: code4.body.userCode, sandbox: true },
});
check('an account without a sandbox is told so', noSandbox.status === 404, `got ${noSandbox.status}`);

const failed = out.filter((ok) => !ok).length;
console.log(`\n${out.length - failed}/${out.length} device approval checks passed`);
process.exit(failed ? 1 : 0);
