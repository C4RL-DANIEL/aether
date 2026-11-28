// Pruning: only sealed rows go, the age rule spares the rest, and the chain
// still verifies across the gap a prune leaves behind.
//   node web/test/audit-prune.mjs
import { createHash } from 'node:crypto';
import { createHarness } from './harness.mjs';

const h = createHarness({ SIGNUP_TOKEN: 'code-1234', ADMIN_TOKEN: 'adm' });
const { db, objects } = h;
const base = h.env;
const admin = { 'x-aether-admin': 'adm' };
const call = (env, path, opts) => h.call(path, opts, env);

const out = [];
const check = (l, ok, d = '') => { out.push(ok); console.log((ok ? 'PASS ' : 'FAIL ') + l + (d ? '  ' + d : '')); };
const seqs = () => db.prepare('SELECT seq, ts FROM audit_log ORDER BY seq').all().map((r) => r.seq);
const digestOf = (s) => createHash('sha256').update(s).digest('hex');
const seals = () => [...objects.keys()].filter((k) => k.startsWith('audit/sealed/')).sort();
const rowsOf = (key) => objects.get(key).body.trim().split('\n').map((l) => JSON.parse(l));
const badSignup = (i) => call(base, '/api/accounts', { headers: { 'cf-connecting-ip': `10.0.0.${i}`, 'x-aether-signup': 'nope' }, body: { name: 'x' } });

await call(base, '/api/admin/audit', { method: 'GET', headers: admin });
for (let i = 1; i <= 3; i += 1) await badSignup(i);
db.exec("UPDATE audit_export SET last_at = 0");
await call(base, '/api/admin/audit', { method: 'GET', headers: admin });
check('three rows sealed', seqs().length === 3 && Number(db.prepare("SELECT last_seq FROM audit_export").get().last_seq) === 3, JSON.stringify(seqs()));

// Age rule: sealed rows past the retention window go; unsealed ones stay.
// The window is overridden to 0 so every sealed row is past it -- backdating ts
// in the table would break the row hashes, which cover ts by design.
for (let i = 4; i <= 5; i += 1) await badSignup(i);
const before = seqs();
const agedEnv = { ...base, AUDIT_RETENTION_MS: 0 };
const pruned = await call(agedEnv, '/api/admin/audit/prune', { headers: admin });
const after = seqs();
check('prune reported the three aged rows', pruned.status === 200 && pruned.body.aged === 3, JSON.stringify(pruned.body));
check('sealed old rows deleted', !after.includes(1) && !after.includes(2) && !after.includes(3), JSON.stringify(before) + ' -> ' + JSON.stringify(after));
check('unsealed old rows kept', after.includes(4) && after.includes(5), JSON.stringify(after));

// Chain across the gap: seal what is left, then verify both seals as a chain.
db.exec("UPDATE audit_export SET last_at = 0");
await call(base, '/api/admin/audit', { method: 'GET', headers: admin });
const [s1, s2] = seals();
check('two seals written', Boolean(s1 && s2), seals().join(', '));

const verify = (rows, prev) => {
  let tip = prev;
  for (const r of rows) {
    const expect = createHash('sha256').update(tip + '|' + [r.ts, r.actor, r.action, r.outcome, r.subject, r.ip, r.detail].join('|')).digest('hex');
    if (r.prev_hash !== tip || r.hash !== expect) return { ok: false, tip };
    tip = r.hash;
  }
  return { ok: true, tip };
};

const sealed1 = objects.get(s1);
const rows1 = rowsOf(s1);
check('seal 1 verifies from genesis', verify(rows1, '').ok, `${rows1.length} rows`);
check('seal 1 digest matches its bytes', sealed1.meta.digest === digestOf(sealed1.body));

const rows2 = rowsOf(s2);
const seal2 = verify(rows2, sealed1.meta.lastHash);
check('seal 2 links to seal 1 across the deleted rows', rows2[0].prev_hash === sealed1.meta.lastHash, `${String(rows2[0].prev_hash).slice(0, 10)}…`);
check('seal 2 verifies from seal 1\'s last hash', seal2.ok, `${rows2.length} rows`);

// Budget rule: oldest sealed rows trimmed to get under a small budget.
for (let i = 20; i < 30; i += 1) await badSignup(i);
db.exec("UPDATE audit_export SET last_at = 0");
await call(base, '/api/admin/audit', { method: 'GET', headers: admin });
db.prepare("UPDATE audit_export SET last_cap_at = 0").run();
const beforeCap = seqs();
const capEnv = { ...base, AUDIT_D1_BUDGET_BYTES: 900 };
const capped = await call(capEnv, '/api/admin/audit/prune', { headers: admin });
const afterCap = seqs();
check('cap prune trimmed something', capped.status === 200 && capped.body.trimmed > 0, JSON.stringify(capped.body));
check('cap prune removed the oldest rows', !afterCap.includes(beforeCap[0]), JSON.stringify(beforeCap) + ' -> ' + JSON.stringify(afterCap));
check('cap prune kept the newest rows', afterCap.includes(beforeCap.at(-1)), JSON.stringify(afterCap));
check('cap prune never touched unsealed rows', (() => {
  const cursor = Number(db.prepare("SELECT last_seq FROM audit_export").get().last_seq);
  const unsealed = afterCap.filter((s) => s > cursor);
  const stillThere = db.prepare('SELECT COUNT(*) AS n FROM audit_log WHERE seq > ?').get(cursor).n;
  return unsealed.length === stillThere;
})(), JSON.stringify(afterCap));

// Integrity: editing a logged row in D1 breaks that row's hash, while the file
// already sealed in R2 still verifies.
{
  const s2key = seals().at(-1);
  const sealedBefore = objects.get(s2key).body;
  const victim = db.prepare('SELECT * FROM audit_log ORDER BY seq DESC LIMIT 1').get();
  db.prepare("UPDATE audit_log SET detail = 'tampered' WHERE seq = ?").run(victim.seq);
  const row = db.prepare('SELECT * FROM audit_log WHERE seq = ?').get(victim.seq);
  const expect = createHash('sha256')
    .update((row.prev_hash || '') + '|' + [row.ts, row.actor, row.action, row.outcome, row.subject, row.ip, row.detail].join('|'))
    .digest('hex');
  check('editing a D1 row no longer matches its hash', expect !== row.hash);
  check('the sealed copy is unchanged by that edit', objects.get(s2key).body === sealedBefore && digestOf(sealedBefore) === objects.get(s2key).meta.digest);
}

const failed = out.filter((o) => !o).length;
console.log(`\n${out.length - failed}/${out.length} prune checks passed`);
process.exit(failed ? 1 : 0);
