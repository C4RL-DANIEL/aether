// A sandbox workspace is a normal workspace with a flag and a TTL; these checks
// prove the endpoints and, more importantly, that its key cannot reach a real
// workspace and a real key cannot see the sandbox.
//   node web/test/sandbox.mjs
import { createHarness } from './harness.mjs';

const h = createHarness({ SIGNUP_TOKEN: 'code-1234', ADMIN_TOKEN: 'adm' });
const { db, deleted } = h;
const call = (path, opts) => h.call(path, opts);

const out = [];
const check = (l, ok, d = '') => { out.push(ok); console.log((ok ? 'PASS ' : 'FAIL ') + l + (d ? '  ' + d : '')); };
const admin = { 'x-aether-admin': 'adm' };
const ip = (n) => ({ 'cf-connecting-ip': `7.7.7.${n}` });

await call('/api/admin/audit', { method: 'GET', headers: admin });
const account = await call('/api/accounts', { headers: { ...ip(1), 'x-aether-signup': 'code-1234' }, body: { name: 'Owner' } });
const ACC = { ...ip(1), 'x-aether-account': account.body.accountKey };
check('account created', account.status === 201, `got ${account.status}`);

// 1. create
const created = await call('/api/sandbox', { headers: ACC, body: { name: 'Playground' } });
const sandbox = created.body.workspace || {};
const KEY = { 'x-aether-workspace': '', 'x-aether-key': created.body.apiKey };
check('sandbox created', created.status === 201 && sandbox.sandbox === true, `got ${created.status}`);
check('key is a workspace key', /^aeth_[0-9a-f]{48}$/.test(created.body.apiKey || ''));
check('24h TTL returned', Math.abs((sandbox.expiresAt - Date.now()) - 86400000) < 60000, String(sandbox.expiresAt));

// 2. one per account
const again = await call('/api/sandbox', { headers: ACC, body: {} });
check('second sandbox refused with the existing one', again.status === 409 && again.body.workspace.id === sandbox.id, `got ${again.status}`);

// 3. scoping
const devices = await call('/api/devices', { method: 'GET', headers: KEY });
check('sandbox key reads its own workspace', devices.status === 200 && devices.body.devices.length === 0, `got ${devices.status}`);
const cross = await call('/api/accounts/me', { method: 'GET', headers: KEY });
check('sandbox key cannot read the account', cross.status === 401, `got ${cross.status}`);

// 4. reset wipes rows, keeps the key
db.prepare("INSERT INTO devices (id, workspace_id, name, token_hash, created_at) VALUES ('d1','" + sandbox.id + "','box','h1',1)").run();
db.prepare("INSERT INTO commands (id, workspace_id, device_id, action, status, created_at) VALUES ('c1','" + sandbox.id + "','d1','clipboard.read','queued',1)").run();
db.prepare("INSERT INTO sync_docs (workspace_id, kind, doc_id, payload, updated_at) VALUES ('" + sandbox.id + "','conversation','x','{}',1)").run();
db.prepare("INSERT INTO uploads (id, workspace_id, object_key, bytes, type, created_at) VALUES ('u1','" + sandbox.id + "','sbx/u1.txt',5,'text/plain',1)").run();
const reset = await call('/api/sandbox/reset', { headers: KEY });
const left = db.prepare('SELECT (SELECT COUNT(*) FROM devices) AS d, (SELECT COUNT(*) FROM commands) AS c, (SELECT COUNT(*) FROM sync_docs) AS s, (SELECT COUNT(*) FROM uploads) AS u').get();
check('reset reported ok', reset.status === 200 && reset.body.ok === true, `got ${reset.status}`);
check('reset wiped devices, commands, sync docs and uploads', left.d + left.c + left.s + left.u === 0, JSON.stringify(left));
check('reset removed the stored object', deleted.includes('sbx/u1.txt'), deleted.join(','));
check('reset kept the key working', (await call('/api/devices', { method: 'GET', headers: KEY })).status === 200);
check('reset extended the TTL', reset.body.expiresAt > sandbox.expiresAt, `${sandbox.expiresAt} -> ${reset.body.expiresAt}`);


// 4b. isolation: a sandbox key cannot reach a real workspace
{
  const real = await call('/api/workspaces', { headers: ip(3), body: { name: 'Real Workspace' } });
  const REAL = { 'x-aether-key': real.body.apiKey };
  const realId = real.body.workspace.id;
  const REAL_DEV = 'a'.repeat(16);
  const SBX_DEV = 'b'.repeat(16);
  const REAL_CMD = 'c'.repeat(16);

  db.prepare("INSERT INTO devices (id, workspace_id, name, token_hash, created_at) VALUES (?, ?, 'real-box', 'rh1', 1)").run(REAL_DEV, realId);
  db.prepare("INSERT INTO commands (id, workspace_id, device_id, action, status, created_at) VALUES (?, ?, ?, 'clipboard.read', 'queued', 1)").run(REAL_CMD, realId, REAL_DEV);
  db.prepare("INSERT INTO sync_docs (workspace_id, kind, doc_id, payload, updated_at) VALUES (?, 'conversation', 'real-doc', '{\"secret\":true}', 1)").run(realId);
  db.prepare("INSERT INTO devices (id, workspace_id, name, token_hash, created_at) VALUES (?, ?, 'sandbox-box', 'sh1', 1)").run(SBX_DEV, sandbox.id);

  const seenDevices = await call('/api/devices', { method: 'GET', headers: KEY });
  check('sandbox key does not list the real device', seenDevices.status === 200 && !seenDevices.body.devices.some((d) => d.id === REAL_DEV), JSON.stringify(seenDevices.body.devices.map((d) => d.id)));
  const seenCommands = await call('/api/commands', { method: 'GET', headers: KEY });
  check('sandbox key does not list real commands', seenCommands.status === 200 && !seenCommands.body.commands.some((c) => c.id === REAL_CMD), JSON.stringify(seenCommands.body.commands.map((c) => c.id)));

  const hijack = await call('/api/devices/' + REAL_DEV + '/command', { headers: KEY, body: { action: 'clipboard.read' } });
  check('sandbox key cannot queue on the real device', hijack.status === 404, `got ${hijack.status}`);
  const own = await call('/api/devices/' + SBX_DEV + '/command', { headers: KEY, body: { action: 'clipboard.read' } });
  check('sandbox key can queue on its own device', own.status === 201, `got ${own.status}`);

  await call('/api/devices/' + REAL_DEV, { method: 'DELETE', headers: KEY });
  check('sandbox key cannot delete the real device', Boolean(db.prepare('SELECT id FROM devices WHERE id = ?').get(REAL_DEV)));

  const sandboxSync = await call('/api/sync?kind=conversation', { method: 'GET', headers: KEY });
  check('sandbox key cannot read the real sync doc', sandboxSync.status === 200 && !JSON.stringify(sandboxSync.body).includes('real-doc'), JSON.stringify(sandboxSync.body).slice(0, 60));

  const realView = await call('/api/commands', { method: 'GET', headers: REAL });
  check('real key cannot see sandbox commands', realView.status === 200 && !realView.body.commands.some((c) => c.id !== REAL_CMD), JSON.stringify(realView.body.commands.map((c) => c.id)));
  const realDevices = await call('/api/devices', { method: 'GET', headers: REAL });
  check('real key cannot see the sandbox device', realDevices.status === 200 && !realDevices.body.devices.some((d) => d.id === SBX_DEV), JSON.stringify(realDevices.body.devices.map((d) => d.id)));
}


// 4c. the panel holds the account key, not each workspace's key, so an account
// may act on a sandbox it owns by id — and on nothing else.
{
  const accKey = account.body.accountKey;
  const viaAccount = await call('/api/sandbox/reset', { headers: { 'x-aether-account': accKey }, body: { workspaceId: sandbox.id } });
  check('account key can reset its own sandbox', viaAccount.status === 200, `got ${viaAccount.status}`);
  check('account-key reset returns a new TTL', Number(viaAccount.body.expiresAt) > Date.now());

  const plain = await call('/api/workspaces', { headers: ip(4), body: { name: 'Not a sandbox' } });
  const wrong = await call('/api/sandbox/reset', { headers: { 'x-aether-account': accKey }, body: { workspaceId: plain.body.workspace.id } });
  check('account key cannot reset a real workspace', wrong.status === 404, `got ${wrong.status}`);

  const stranger = await call('/api/accounts', { headers: { ...ip(5), 'x-aether-signup': 'code-1234' }, body: { name: 'Stranger' } });
  const strangerKey = stranger.body.accountKey;
  const strangerSandbox = await call('/api/sandbox', { headers: { 'x-aether-account': strangerKey }, body: {} });
  const theft = await call('/api/sandbox/reset', { headers: { 'x-aether-account': strangerKey }, body: { workspaceId: sandbox.id } });
  check("another account cannot reset someone else's sandbox", theft.status === 404, `got ${theft.status}`);

  const removed = await call('/api/sandbox?workspaceId=' + strangerSandbox.body.workspace.id, { method: 'DELETE', headers: { 'x-aether-account': strangerKey } });
  check('account key can delete its own sandbox', removed.status === 200, `got ${removed.status}`);
  const dead = await call('/api/devices', { method: 'GET', headers: { 'x-aether-key': strangerSandbox.body.apiKey } });
  check('the deleted sandbox key stops working', dead.status === 401, `got ${dead.status}`);
}

// 5. a real workspace cannot be reset through this route
const real = await call('/api/workspaces', { headers: ip(2), body: { name: 'Real' } });
const realReset = await call('/api/sandbox/reset', { headers: { 'x-aether-key': real.body.apiKey } });
check('non-sandbox key is refused', realReset.status === 404, `got ${realReset.status}`);

// 6. expiry reaping runs on the maintenance tick
db.prepare("UPDATE workspaces SET expires_at = 0 WHERE id = ?").run(sandbox.id);
db.exec("UPDATE audit_export SET last_at = 0");
await call('/api/health', { method: 'GET' });
const gone = db.prepare('SELECT id FROM workspaces WHERE id = ?').get(sandbox.id);
const link = db.prepare('SELECT workspace_id FROM account_workspaces WHERE workspace_id = ?').get(sandbox.id);
check('expired sandbox reaped', !gone && !link, JSON.stringify(gone));

// 7. delete path
const second = await call('/api/sandbox', { headers: ACC, body: { name: 'Again' } });
const KEY2 = { 'x-aether-key': second.body.apiKey };
const removed = await call('/api/sandbox', { method: 'DELETE', headers: KEY2 });
check('delete removed the sandbox', removed.status === 200 && !db.prepare('SELECT id FROM workspaces WHERE id = ?').get(second.body.workspace.id));
check('deleted sandbox key no longer works', (await call('/api/devices', { method: 'GET', headers: KEY2 })).status === 401);

// 8. audited
const audited = await call('/api/admin/audit', { method: 'GET', headers: admin });
const actions = (audited.body.entries || []).map((e) => e.action);
check('sandbox events are audited', ['sandbox.create', 'sandbox.reset', 'sandbox.delete'].every((a) => actions.includes(a)), actions.join(','));

// 9. pairing: one tap, emptied workspace, a key that replaces the old one
{
  const fresh = await call('/api/sandbox', { headers: ACC, body: { name: 'Pair me' } });
  const id = fresh.body.workspace.id;
  db.prepare("INSERT INTO devices (id, workspace_id, name, token_hash, created_at) VALUES (?, ?, 'leftover', 'lh1', 1)").run('d'.repeat(16), id);

  const paired = await call('/api/sandbox/pair', { headers: { 'x-aether-account': account.body.accountKey }, body: { workspaceId: id } });
  check('pair hands out a key', paired.status === 200 && /^aeth_[0-9a-f]{48}$/.test(paired.body.apiKey || ''), `got ${paired.status}`);
  check('pair emptied the sandbox', !db.prepare('SELECT id FROM devices WHERE workspace_id = ?').get(id));
  check('pair reset the TTL', Math.abs((paired.body.workspace.expiresAt - Date.now()) - 86400000) < 60000);
  const deadKey = await call('/api/devices', { method: 'GET', headers: { 'x-aether-key': fresh.body.apiKey } });
  check('the pre-pair key is dead', deadKey.status === 401, `got ${deadKey.status}`);
  const liveKey = await call('/api/devices', { method: 'GET', headers: { 'x-aether-key': paired.body.apiKey } });
  check('the paired key works', liveKey.status === 200, `got ${liveKey.status}`);
  const audit = await call('/api/admin/audit', { method: 'GET', headers: admin });
  check('pair is audited', (audit.body.entries || []).some((e) => e.action === 'sandbox.pair'));
  const notSandbox = await call('/api/sandbox/pair', { headers: { 'x-aether-key': real.body.apiKey }, body: {} });
  check('a real workspace key cannot pair', notSandbox.status === 404, `got ${notSandbox.status}`);
}

const failed = out.filter((o) => !o).length;
console.log(`\n${out.length - failed}/${out.length} sandbox checks passed`);
process.exit(failed ? 1 : 0);
