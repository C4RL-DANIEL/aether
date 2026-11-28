// Failed authentication is counted per client IP and answered with an escalating
// wait; a success clears the streak.
//   node web/test/auth-throttle.mjs
import { createHash } from 'node:crypto';
import { createHarness } from './harness.mjs';

const h = createHarness();
const { db } = h;
const mkEnv = (extra = {}) => ({ ...h.env, ...extra });
const call = (env, path, opts) => h.call(path, opts, env);

const results = [];
const check = (label, ok, detail = '') => {
  results.push({ label, ok });
  console.log((ok ? 'PASS ' : 'FAIL ') + label + (detail ? '  ' + detail : ''));
};

// --- 1. closed without SIGNUP_TOKEN ---------------------------------------
{
  const env = mkEnv();
  const r = await call(env, '/api/accounts', { body: { name: 'x' } });
  check('no SIGNUP_TOKEN -> 503', r.status === 503, `got ${r.status}`);
}

// --- 2. ten bad signup codes lock the IP, eleventh gets 429 ----------------
const base = mkEnv({ SIGNUP_TOKEN: 'code-1234', ADMIN_TOKEN: 'adm' });
{
  const ip = { 'cf-connecting-ip': '1.2.3.4' };
  const codes = [];
  for (let i = 1; i <= 10; i += 1) {
    const r = await call(base, '/api/accounts', { headers: { ...ip, 'x-aether-signup': 'wrong' }, body: { name: 'x' } });
    codes.push(r.status);
  }
  const blocked = await call(base, '/api/accounts', { headers: { ...ip, 'x-aether-signup': 'wrong' }, body: { name: 'x' } });
  check('10 bad codes all 401', codes.every((s) => s === 401), codes.join(','));
  check('11th attempt is 429 with retry-after', blocked.status === 429 && Number(blocked.retryAfter) >= 60, `${blocked.status} retry=${blocked.retryAfter}`);
  check('lock message names the wait', /Try again in \d+s/.test(blocked.body.error || ''), blocked.body.error);

  const other = await call(base, '/api/accounts', { headers: { 'cf-connecting-ip': '5.6.7.8', 'x-aether-signup': 'code-1234' }, body: { name: 'Owner' } });
  check('different IP with the right code -> 201', other.status === 201 && /^aetha_[0-9a-f]{48}$/.test(other.body.accountKey || ''), `${other.status}`);
  var accountKey = other.body.accountKey;
  var accountId = other.body.account.id;
}

// --- 3. unknown account key is counted and audited -------------------------
{
  const ip = { 'cf-connecting-ip': '5.6.7.8' };
  const r = await call(base, '/api/accounts/me', { method: 'GET', headers: { ...ip, 'x-aether-account': 'aetha_' + '0'.repeat(48) } });
  check('unknown account key -> 401', r.status === 401, `got ${r.status}`);
  const good = await call(base, '/api/accounts/me', { method: 'GET', headers: { ...ip, 'x-aether-account': accountKey } });
  check('valid account key -> 200', good.status === 200, `got ${good.status}`);
}

// --- 4. admin console: constant-time compare + audit endpoint --------------
{
  const bad = await call(base, '/api/admin/audit', { method: 'GET', headers: { 'x-aether-admin': 'nope' } });
  check('wrong admin token -> 404', bad.status === 404, `got ${bad.status}`);
  const ok = await call(base, '/api/admin/audit', { method: 'GET', headers: { 'x-aether-admin': 'adm' } });
  check('admin audit -> 200', ok.status === 200 && Array.isArray(ok.body.entries), `got ${ok.status}`);
  const entries = ok.body.entries || [];
  const actions = entries.map((e) => `${e.action}:${e.outcome}`);
  check('audit recorded signup denials', actions.filter((a) => a === 'account.create:denied').length === 10, String(actions.filter((a) => a === 'account.create:denied').length));
  check('audit recorded account creation', actions.includes('account.create:ok'));
  check('audit recorded failed auth', actions.includes('auth.failed:denied'));

  // Chain: rows are newest first; walk them oldest -> newest and recompute.
  const ordered = [...entries].reverse();
  let prev = '';
  let chainOk = ordered.length > 0;
  for (const e of ordered) {
    const expect = createHash('sha256')
      .update(prev + '|' + [e.ts, e.actor, e.action, e.outcome, e.subject, e.ip, e.detail].join('|'))
      .digest('hex');
    if (e.prev_hash !== prev || e.hash !== expect) { chainOk = false; break; }
    prev = e.hash;
  }
  check('audit hash chain verifies end to end', chainOk, `${ordered.length} rows`);
  check('no signature/key material in audit rows', !JSON.stringify(entries).includes('aetha_') && !JSON.stringify(entries).includes('code-1234'));
}

// --- 5. device approval is audited ----------------------------------------
{
  const ip = { 'cf-connecting-ip': '9.9.9.9' };
  const code = await call(base, '/api/device/code', { headers: ip, body: {} });
  check('device code issued', code.status === 201 && code.body.userCode, `got ${code.status}`);
  const approve = await call(base, '/api/device/approve', {
    headers: { ...ip, 'x-aether-account': accountKey },
    body: { userCode: code.body.userCode, name: 'Test Machine' },
  });
  check('device approved', approve.status === 200 && approve.body.workspace, `got ${approve.status}`);
  const after = await call(base, '/api/admin/audit', { method: 'GET', headers: { 'x-aether-admin': 'adm' } });
  check('audit recorded device approval', (after.body.entries || []).some((e) => e.action === 'device.approve' && e.actor === accountId));
}

// --- 6. deleting the account is audited -----------------------------------
{
  const del = await call(base, '/api/accounts', { method: 'DELETE', headers: { 'cf-connecting-ip': '5.6.7.8', 'x-aether-account': accountKey } });
  check('account deleted', del.status === 200, `got ${del.status}`);
  const after = await call(base, '/api/admin/audit', { method: 'GET', headers: { 'x-aether-admin': 'adm' } });
  check('audit recorded the delete', (after.body.entries || []).some((e) => e.action === 'account.delete' && e.subject === accountId));
}

const failed = results.filter((r) => !r.ok);
console.log(`\n${results.length - failed.length}/${results.length} checks passed`);
process.exit(failed.length ? 1 : 0);
