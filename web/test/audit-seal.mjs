// The hourly seal: an hour at a time, sealed into R2 with a digest and the
// chain hashes at both ends.
//   node web/test/audit-seal.mjs
import { createHash } from 'node:crypto';
import { createHarness } from './harness.mjs';

const h = createHarness({ SIGNUP_TOKEN: 'code-1234', ADMIN_TOKEN: 'adm' });
const { db, objects } = h;
const env = h.env;
const call = (path, opts) => h.call(path, opts);

const out = [];
const check = (label, ok, detail = '') => { out.push(ok); console.log((ok ? 'PASS ' : 'FAIL ') + label + (detail ? '  ' + detail : '')); };
const admin = { 'x-aether-admin': 'adm' };
const digestOf = (s) => createHash('sha256').update(s).digest('hex');
const sealList = () => [...objects.keys()].filter((k) => k.startsWith('audit/sealed/')).sort();

// Warm the schema, then two audited events.
await call('/api/admin/audit', { method: 'GET', headers: admin });
await call('/api/accounts', { headers: { 'cf-connecting-ip': '7.7.7.7', 'x-aether-signup': 'nope' }, body: { name: 'x' } });
const created = await call('/api/accounts', { headers: { 'cf-connecting-ip': '7.7.7.7', 'x-aether-signup': 'code-1234' }, body: { name: 'Seal Me' } });
check('audited traffic exists', created.status === 201, `got ${created.status}`);

// Seal once: force the hour due, then trigger with a request that adds no audit row.
db.exec("UPDATE audit_export SET last_at = 0");
await call('/api/admin/audit', { method: 'GET', headers: admin });
let seals = sealList();
check('exactly one object sealed', seals.length === 1, seals.join(','));

const first = objects.get(seals[0]);
const rows1 = first.body.trim().split('\n').map((l) => JSON.parse(l));
check('body is NDJSON rows in seq order', rows1.length >= 2 && rows1.every((r, i) => i === 0 || r.seq > rows1[i - 1].seq), `${rows1.length} rows`);
check('digest in metadata matches the bytes', first.meta.digest === digestOf(first.body), `${String(first.meta.digest).slice(0, 12)}…`);
check('metadata names the seq range', first.meta.firstSeq === String(rows1[0].seq) && first.meta.lastSeq === String(rows1.at(-1).seq), `${first.meta.firstSeq}..${first.meta.lastSeq}`);
check('metadata carries the boundary chain hashes', first.meta.firstPrevHash === String(rows1[0].prev_hash) && first.meta.lastHash === rows1.at(-1).hash);

const cursor = db.prepare("SELECT last_seq, last_hash FROM audit_export WHERE id='audit'").get();
check('cursor advanced to the last sealed row', Number(cursor.last_seq) === rows1.at(-1).seq && cursor.last_hash === rows1.at(-1).hash);

// Inside the hour nothing new is sealed.
await call('/api/admin/audit', { method: 'GET', headers: admin });
check('no second seal inside the hour', sealList().length === 1, `${sealList().length} objects`);

// Tamper with D1 and confirm the sealed bytes are untouched.
const victim = rows1[0].seq;
db.prepare('DELETE FROM audit_log WHERE seq = ?').run(victim);
await call('/api/admin/audit', { method: 'GET', headers: admin });
check('sealed bytes survive a D1 row deletion', digestOf(objects.get(seals[0]).body) === first.meta.digest);

// A later window seals only newer rows and links back to the previous seal.
await call('/api/accounts/me', { method: 'GET', headers: { 'cf-connecting-ip': '9.9.9.9', 'x-aether-account': 'aetha_' + '0'.repeat(48) } });
db.exec("UPDATE audit_export SET last_at = 0");
await call('/api/admin/audit', { method: 'GET', headers: admin });
seals = sealList();
check('second seal written after the window', seals.length === 2, `${seals.length} objects`);
const second = objects.get(seals[1]);
const rows2 = second.body.trim().split('\n').map((l) => JSON.parse(l));
check('second seal starts after the first', rows2[0].seq > Number(first.meta.lastSeq), `${rows2[0].seq} > ${first.meta.lastSeq}`);
check('chain links the two seals', second.meta.firstPrevHash === first.meta.lastHash);

const listed = await call('/api/admin/audit/exports', { method: 'GET', headers: admin });
check('admin can list sealed files', listed.status === 200 && listed.body.exports.length === 2, JSON.stringify(listed.body.exports?.length));
check('listing carries no object bodies', !JSON.stringify(listed.body).includes('"hash":'));

const failed = out.filter((o) => !o).length;
console.log(`\n${out.length - failed}/${out.length} export checks passed`);
process.exit(failed ? 1 : 0);
