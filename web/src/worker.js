/**
 * Aether Control Cloud — Worker backend.
 *
 * Serves the static control panel from env.ASSETS and a JSON API from D1.
 * A workspace owns devices; a device is a host agent that polls for commands.
 * Nothing here ever executes shell input: commands are ids from the agent's
 * own fixed catalog, so a leaked key cannot become remote code execution.
 */

const VERSION = '2.0.0';

// Created on first use, like the other lazily-created tables.
const UPLOAD_SCHEMA = `
CREATE TABLE IF NOT EXISTS uploads (
  id TEXT PRIMARY KEY,
  workspace_id TEXT NOT NULL,
  object_key TEXT NOT NULL,
  bytes INTEGER NOT NULL,
  type TEXT NOT NULL,
  created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS uploads_workspace ON uploads (workspace_id, created_at);
`;

/**
 * A reservation is an upload that has been granted quota but not stored yet.
 * It exists so the check and the write are one atomic step: without it two
 * concurrent uploads both read the same usage, both pass, and both store.
 */
const UPLOAD_SCHEMA_EXTRA = `
CREATE TABLE IF NOT EXISTS upload_reservations (
  id TEXT PRIMARY KEY,
  workspace_id TEXT NOT NULL,
  account_id TEXT,
  bytes INTEGER NOT NULL,
  created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS reservations_workspace ON upload_reservations (workspace_id, created_at);
CREATE INDEX IF NOT EXISTS reservations_account ON upload_reservations (account_id, created_at);
`;

const SUBSCRIPTIONS_SCHEMA = `
CREATE TABLE IF NOT EXISTS subscriptions (
  id TEXT PRIMARY KEY,
  account_id TEXT NOT NULL,
  plan TEXT NOT NULL,
  status TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS subscriptions_account ON subscriptions (account_id);
`;

const WEBHOOK_SCHEMA =
  'CREATE TABLE IF NOT EXISTS webhooks (workspace_id TEXT PRIMARY KEY, url TEXT NOT NULL, created_at INTEGER NOT NULL)';

/** A claim older than this belongs to a request that died; it is not usage. */
const RESERVATION_TTL = 120 * 1000;

/**
 * The whole decision, in one statement. SQLite evaluates this against a single
 * snapshot, so concurrent claims cannot both see room that only fits one.
 * A row is inserted only when both the workspace and the account have room;
 * zero inserted rows means the quota is full.
 */
const UPLOAD_RESERVE = `
INSERT INTO upload_reservations (id, workspace_id, account_id, bytes, created_at)
SELECT ?, ?, ?, ?, ?
WHERE
  (SELECT COUNT(*) FROM uploads WHERE workspace_id = ?)
  + (SELECT COUNT(*) FROM upload_reservations WHERE workspace_id = ? AND created_at > ?)
  < ?
  AND
  (SELECT COALESCE(SUM(bytes), 0) FROM uploads WHERE workspace_id = ?)
  + (SELECT COALESCE(SUM(bytes), 0) FROM upload_reservations WHERE workspace_id = ? AND created_at > ?)
  + ? <= ?
  AND (? IS NULL OR (
    (SELECT COUNT(*) FROM uploads WHERE workspace_id IN (SELECT workspace_id FROM account_workspaces WHERE account_id = ?))
    + (SELECT COUNT(*) FROM upload_reservations WHERE account_id = ? AND created_at > ?)
    < ?
    AND
    (SELECT COALESCE(SUM(bytes), 0) FROM uploads WHERE workspace_id IN (SELECT workspace_id FROM account_workspaces WHERE account_id = ?))
    + (SELECT COALESCE(SUM(bytes), 0) FROM upload_reservations WHERE account_id = ? AND created_at > ?)
    + ? <= ?
  ))
`;

/**
 * Two ceilings, and the account one is the same size as the workspace one, not
 * a multiple of it. The budget is per account and shared by its workspaces: if
 * the account cap were workspaces x workspace cap, it could never bind, and
 * creating more workspaces really would multiply what a key can store. One
 * shared budget is the only shape where "add another workspace" buys nothing.
 */
function quotaFor(account) {
  const tier = TIERS[(account && account.tier) || 'free'] || TIERS.free;
  return {
    workspace: { uploads: tier.uploads, bytes: tier.uploadBytes },
    account: { uploads: tier.uploads, bytes: tier.uploadBytes },
  };
}

const SCHEMA = `
CREATE TABLE IF NOT EXISTS workspaces (
  id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  key_hash TEXT NOT NULL UNIQUE,
  created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS accounts (
  id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  tier TEXT NOT NULL DEFAULT 'free',
  token_hash TEXT NOT NULL UNIQUE,
  created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS account_workspaces (
  account_id TEXT NOT NULL,
  workspace_id TEXT NOT NULL UNIQUE,
  created_at INTEGER NOT NULL,
  PRIMARY KEY (account_id, workspace_id)
);
CREATE TABLE IF NOT EXISTS devices (
  id TEXT PRIMARY KEY,
  workspace_id TEXT NOT NULL,
  name TEXT NOT NULL,
  platform TEXT,
  arch TEXT,
  token_hash TEXT NOT NULL UNIQUE,
  stats TEXT,
  last_seen INTEGER,
  created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS commands (
  id TEXT PRIMARY KEY,
  workspace_id TEXT NOT NULL,
  device_id TEXT NOT NULL,
  action TEXT NOT NULL,
  status TEXT NOT NULL,
  output TEXT,
  created_at INTEGER NOT NULL,
  finished_at INTEGER
);
CREATE INDEX IF NOT EXISTS idx_commands_device ON commands (device_id, status);
CREATE INDEX IF NOT EXISTS idx_commands_workspace ON commands (workspace_id, created_at);
CREATE INDEX IF NOT EXISTS idx_devices_workspace ON devices (workspace_id);
CREATE TABLE IF NOT EXISTS sync_docs (
  workspace_id TEXT NOT NULL,
  kind TEXT NOT NULL,
  doc_id TEXT NOT NULL,
  payload TEXT NOT NULL,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (workspace_id, kind, doc_id)
);
CREATE INDEX IF NOT EXISTS idx_sync_workspace ON sync_docs (workspace_id, kind, updated_at);
CREATE TABLE IF NOT EXISTS apps (
  id TEXT PRIMARY KEY,
  workspace_id TEXT NOT NULL,
  slug TEXT NOT NULL,
  name TEXT NOT NULL,
  description TEXT,
  manifest TEXT NOT NULL,
  token_hash TEXT NOT NULL UNIQUE,
  last_seen INTEGER,
  created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS app_jobs (
  id TEXT PRIMARY KEY,
  workspace_id TEXT NOT NULL,
  app_id TEXT NOT NULL,
  action TEXT NOT NULL,
  input TEXT,
  status TEXT NOT NULL,
  output TEXT,
  created_at INTEGER NOT NULL,
  finished_at INTEGER
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_apps_workspace_slug ON apps (workspace_id, slug);
CREATE INDEX IF NOT EXISTS idx_jobs_app ON app_jobs (app_id, status);
CREATE INDEX IF NOT EXISTS idx_jobs_workspace ON app_jobs (workspace_id, created_at);
CREATE TABLE IF NOT EXISTS device_codes (
  code_hash TEXT PRIMARY KEY,
  user_code TEXT NOT NULL UNIQUE,
  account_id TEXT,
  workspace_key TEXT,
  workspace_name TEXT,
  workspace_id TEXT,
  status TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  approved_at INTEGER
);
CREATE INDEX IF NOT EXISTS idx_device_codes_expiry ON device_codes (expires_at);
CREATE TABLE IF NOT EXISTS auth_failures (
  subject TEXT NOT NULL,
  window_start INTEGER NOT NULL,
  count INTEGER NOT NULL,
  locked_until INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (subject, window_start)
);
CREATE INDEX IF NOT EXISTS idx_auth_failures_lock ON auth_failures (locked_until);
CREATE TABLE IF NOT EXISTS audit_export (
  id TEXT PRIMARY KEY,
  last_seq INTEGER NOT NULL,
  last_hash TEXT NOT NULL,
  last_at INTEGER NOT NULL
);
INSERT OR IGNORE INTO audit_export (id, last_seq, last_hash, last_at) VALUES ('audit', 0, '', 0);
CREATE TABLE IF NOT EXISTS audit_log (
  seq INTEGER PRIMARY KEY AUTOINCREMENT,
  ts INTEGER NOT NULL,
  actor TEXT,
  action TEXT NOT NULL,
  outcome TEXT NOT NULL,
  subject TEXT,
  ip TEXT,
  detail TEXT,
  prev_hash TEXT NOT NULL,
  hash TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_audit_ts ON audit_log (ts);
`;

const CORS = {
  'access-control-allow-origin': '*',
  'access-control-allow-headers': 'content-type, x-aether-key, x-aether-device',
  'access-control-allow-methods': 'GET, POST, DELETE, OPTIONS',
};

const json = (data, status = 200, headers = {}) =>
  new Response(JSON.stringify(data), {
    status,
    headers: {
      'content-type': 'application/json; charset=utf-8',
      'cache-control': 'no-store',
      ...CORS,
      ...headers,
    },
  });

// Byte counts in an error message read better as MB than as digits.
const megabytes = (bytes) => `${(bytes / 1048576).toFixed(1)} MB`;

const hex = (bytes) =>
  Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');

const randomHex = (n) => hex(crypto.getRandomValues(new Uint8Array(n)));

async function sha256(text) {
  const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(text));
  return hex(new Uint8Array(digest));
}

async function readJson(request) {
  const text = await request.text();
  if (!text) return {};
  try {
    return JSON.parse(text);
  } catch {
    throw new Error('Invalid JSON body.');
  }
}

let schemaReady = false;

const STATEMENTS = SCHEMA.split(';')
  .map((sql) => sql.trim())
  .filter(Boolean);

async function ensureSchema(env) {
  if (schemaReady) return;
  for (const sql of STATEMENTS) {
    try {
      await env.DB.prepare(sql).run();
    } catch (error) {
      // Re-running an idempotent CREATE after a cold start is expected to be a
      // no-op; anything else is a real problem and should surface.
      if (!/already exists/i.test(String(error && error.message))) throw error;
    }
  }
  // Additive migration: deployments created before host actions took arguments
  // have a `commands` table without the column. SQLite has no IF NOT EXISTS for
  // ALTER, so a duplicate-column error is the expected no-op here.
  try {
    await env.DB.prepare('ALTER TABLE commands ADD COLUMN args TEXT').run();
  } catch (error) {
    if (!/duplicate column/i.test(String(error && error.message))) throw error;
  }
  try {
    await env.DB.prepare('ALTER TABLE audit_export ADD COLUMN last_cap_at INTEGER NOT NULL DEFAULT 0').run();
  } catch (error) {
    if (!/duplicate column/i.test(String(error && error.message))) throw error;
  }
  for (const sql of [
    'ALTER TABLE workspaces ADD COLUMN sandbox INTEGER NOT NULL DEFAULT 0',
    'ALTER TABLE workspaces ADD COLUMN expires_at INTEGER',
  ]) {
    try {
      await env.DB.prepare(sql).run();
    } catch (error) {
      if (!/duplicate column/i.test(String(error && error.message))) throw error;
    }
  }
  // These were created on first use; deleting a workspace touches all of them,
  // so they exist before the first delete rather than after the first upload.
  for (const schema of [UPLOAD_SCHEMA, UPLOAD_SCHEMA_EXTRA, WEBHOOK_SCHEMA]) {
    for (const statement of schema.split(';').map((sql) => sql.trim()).filter(Boolean)) {
      await env.DB.prepare(statement).run();
    }
  }
  schemaReady = true;
}

/** Stored uploads plus live claims, so a slot in flight is never double-sold. */
async function uploadUsage(env, workspaceId, cutoff) {
  const row = await env.DB
    .prepare(
      `SELECT
         (SELECT COUNT(*) FROM uploads WHERE workspace_id = ?)
         + (SELECT COUNT(*) FROM upload_reservations WHERE workspace_id = ? AND created_at > ?) AS uploads,
         (SELECT COALESCE(SUM(bytes), 0) FROM uploads WHERE workspace_id = ?)
         + (SELECT COALESCE(SUM(bytes), 0) FROM upload_reservations WHERE workspace_id = ? AND created_at > ?) AS bytes`,
    )
    .bind(workspaceId, workspaceId, cutoff, workspaceId, workspaceId, cutoff)
    .first();
  return {
    uploads: Number(row && row.uploads ? row.uploads : 0),
    bytes: Number(row && row.bytes ? row.bytes : 0),
  };
}

async function accountUploadUsage(env, account, cutoff) {
  if (!account) return { uploads: 0, bytes: 0 };
  const row = await env.DB
    .prepare(
      `SELECT
         (SELECT COUNT(*) FROM uploads WHERE workspace_id IN (SELECT workspace_id FROM account_workspaces WHERE account_id = ?))
         + (SELECT COUNT(*) FROM upload_reservations WHERE account_id = ? AND created_at > ?) AS uploads,
         (SELECT COALESCE(SUM(bytes), 0) FROM uploads WHERE workspace_id IN (SELECT workspace_id FROM account_workspaces WHERE account_id = ?))
         + (SELECT COALESCE(SUM(bytes), 0) FROM upload_reservations WHERE account_id = ? AND created_at > ?) AS bytes`,
    )
    .bind(account.id, account.id, cutoff, account.id, account.id, cutoff)
    .first();
  return {
    uploads: Number(row && row.uploads ? row.uploads : 0),
    bytes: Number(row && row.bytes ? row.bytes : 0),
  };
}

/** The account that owns a workspace, or null for an unowned workspace. */
async function accountForWorkspace(env, workspaceId) {
  return env.DB
    .prepare(
      'SELECT a.* FROM accounts a JOIN account_workspaces aw ON aw.account_id = a.id WHERE aw.workspace_id = ?',
    )
    .bind(workspaceId)
    .first();
}

async function workspaceFromKey(request, env) {
  const key = (request.headers.get('x-aether-key') || '').trim();
  if (!key.startsWith('aeth_')) return null;
  const hash = await sha256(key);
  return env.DB.prepare('SELECT * FROM workspaces WHERE key_hash = ?').bind(hash).first();
}

async function accountFromToken(request, env) {
  const token = (request.headers.get('x-aether-account') || '').trim();
  if (!token) return null;
  const hash = await sha256(token);
  const account = await env.DB.prepare('SELECT * FROM accounts WHERE token_hash = ?').bind(hash).first();
  const subject = authSubject(request);
  if (!account) {
    await noteAuthFailure(env, subject);
    await audit(env, {
      action: 'auth.failed',
      outcome: 'denied',
      ip: clientIp(request),
      detail: 'unknown account key',
    });
    return null;
  }
  await clearAuthFailures(env, subject);
  return account;
}

/**
 * Create an account and mint its key. This is the only place accounts are
 * created, and it stays closed unless the owner sets SIGNUP_TOKEN: open
 * registration would let anyone spend the deployment's quota.
 */
async function createAccount(request, env) {
  if (!env.SIGNUP_TOKEN) {
    return json({ error: 'Signups are not enabled on this deployment.' }, 503);
  }

  const supplied = (request.headers.get('x-aether-signup') || '').trim();
  if (!(await tokenMatches(supplied, env.SIGNUP_TOKEN))) {
    const lock = await noteAuthFailure(env, authSubject(request));
    await audit(env, {
      action: 'account.create',
      outcome: 'denied',
      ip: clientIp(request),
      detail: lock ? `bad signup code, locked ${lock}s` : 'bad signup code',
    });
    return json({ error: 'That signup code is not valid.' }, 401);
  }

  const body = await readJson(request);
  const name = String(body.name || '').trim().slice(0, 60) || 'Personal';
  const id = randomHex(8);
  const accountKey = `aetha_${randomHex(24)}`;

  await env.DB
    .prepare('INSERT INTO accounts (id, name, tier, token_hash, created_at) VALUES (?, ?, ?, ?, ?)')
    .bind(id, name, 'free', await sha256(accountKey), Date.now())
    .run();

  await clearAuthFailures(env, authSubject(request));
  await audit(env, {
    action: 'account.create',
    outcome: 'ok',
    actor: 'signup',
    subject: id,
    ip: clientIp(request),
    detail: name,
  });

  return json({ account: { id, name, tier: 'free' }, accountKey, plan: TIERS.free }, 201);
}

/** Drop a workspace's rows and the objects its uploads pointed at. */
async function wipeWorkspace(env, workspaceId) {
  const uploads = await env.DB
    .prepare('SELECT object_key FROM uploads WHERE workspace_id = ?')
    .bind(workspaceId)
    .all();
  await env.DB.batch([
    env.DB.prepare('DELETE FROM commands WHERE workspace_id = ?').bind(workspaceId),
    env.DB.prepare('DELETE FROM devices WHERE workspace_id = ?').bind(workspaceId),
    env.DB.prepare('DELETE FROM app_jobs WHERE workspace_id = ?').bind(workspaceId),
    env.DB.prepare('DELETE FROM apps WHERE workspace_id = ?').bind(workspaceId),
    env.DB.prepare('DELETE FROM sync_docs WHERE workspace_id = ?').bind(workspaceId),
    env.DB.prepare('DELETE FROM upload_reservations WHERE workspace_id = ?').bind(workspaceId),
    env.DB.prepare('DELETE FROM webhooks WHERE workspace_id = ?').bind(workspaceId),
    env.DB.prepare('DELETE FROM uploads WHERE workspace_id = ?').bind(workspaceId),
  ]);
  if (env.FILES) {
    for (const row of uploads.results || []) {
      await env.FILES.delete(row.object_key).catch(() => {});
    }
  }
}

/** Remove a workspace and every row that pointed at it. */
async function deleteWorkspace(env, workspaceId) {
  await wipeWorkspace(env, workspaceId);
  await env.DB.batch([
    env.DB.prepare('DELETE FROM account_workspaces WHERE workspace_id = ?').bind(workspaceId),
    env.DB.prepare('DELETE FROM workspaces WHERE id = ?').bind(workspaceId),
  ]);
}

/**
 * The sandbox a request may act on, and who is acting: either the sandbox's own
 * workspace key, or an account key plus the workspace id. The panel lists every
 * workspace an account owns but only holds the keys it created itself.
 */
async function sandboxFor(request, env, workspaceId) {
  const byKey = await workspaceFromKey(request, env);
  if (byKey && byKey.sandbox) return { workspace: byKey, actor: 'workspace' };

  const account = await accountFromToken(request, env);
  if (!account || !workspaceId) return null;
  const workspace = await env.DB
    .prepare(
      'SELECT w.* FROM workspaces w JOIN account_workspaces aw ON aw.workspace_id = w.id WHERE w.id = ? AND aw.account_id = ? AND w.sandbox = 1',
    )
    .bind(workspaceId, account.id)
    .first();
  return workspace ? { workspace, actor: account.id } : null;
}

const SANDBOX_TTL_MS = 24 * 60 * 60 * 1000;

/**
 * Start a pairing session on a sandbox: empty it, mint a key, restart its clock.
 * Both the pair route and the approval page go through this, so "a pairing
 * starts from nothing, and the only copy of the key goes to the machine" is
 * written once.
 */
async function startSandboxPairing(env, workspace) {
  await wipeWorkspace(env, workspace.id);
  const apiKey = `aeth_${randomHex(24)}`;
  const expiresAt = Date.now() + SANDBOX_TTL_MS;
  await env.DB
    .prepare('UPDATE workspaces SET key_hash = ?, expires_at = ? WHERE id = ?')
    .bind(await sha256(apiKey), expiresAt, workspace.id)
    .run();
  return { apiKey, expiresAt };
}

/** Delete sandboxes whose TTL has passed; runs on the hourly maintenance tick. */
async function reapSandboxes(env, now = Date.now()) {
  const rows = await env.DB
    .prepare('SELECT id FROM workspaces WHERE sandbox = 1 AND expires_at IS NOT NULL AND expires_at < ? LIMIT 20')
    .bind(now)
    .all();
  let removed = 0;
  for (const row of rows.results || []) {
    await deleteWorkspace(env, row.id);
    removed += 1;
  }
  return removed;
}

/** Delete an account and everything it owns. Shared by both delete routes. */
async function deleteAccount(env, accountId) {
  const links = await env.DB
    .prepare('SELECT workspace_id FROM account_workspaces WHERE account_id = ?')
    .bind(accountId)
    .all();
  for (const row of links.results || []) await deleteWorkspace(env, row.workspace_id);
  await env.DB.prepare('DELETE FROM accounts WHERE id = ?').bind(accountId).run();
  return (links.results || []).length;
}

const TIERS = {
  free: {
    id: 'free',
    label: 'Free',
    subscription: 'none',
    workspaces: 3,
    devices: 5,
    uploads: 100,
    uploadBytes: 100 * 1024 * 1024,
    includes: ['Cloud relay', 'D1 storage', 'Unlimited actions', 'Ecosystem apps'],
  },
  pro: {
    id: 'pro',
    label: 'Pro',
    subscription: 'active',
    price: { usd: 9, currency: 'USD', period: 'month' },
    workspaces: 10,
    devices: 25,
    uploads: 500,
    uploadBytes: 250 * 1024 * 1024,
    includes: ['Cloud relay', 'D1 storage', 'Unlimited actions', 'Ecosystem apps', 'Priority support'],
  },
};

/**
 * Constant-time-ish comparison. Both sides are hashed first so the loop never
 * reveals where the strings differ, and lengths cannot be inferred from timing.
 */
async function tokenMatches(supplied, expected) {
  if (!supplied || !expected) return false;
  const [left, right] = await Promise.all([sha256(supplied), sha256(expected)]);
  if (left.length !== right.length) return false;
  let diff = 0;
  for (let i = 0; i < left.length; i += 1) diff |= left.charCodeAt(i) ^ right.charCodeAt(i);
  return diff === 0;
}

/* ------------------------------------------------------- auth hardening */

// Failed authentication is counted per client IP in fixed windows, and past the
// threshold the caller waits out an escalating lock instead of being disabled
// outright. The ceiling follows NIST SP 800-63B (no more than 100 consecutive
// failures on one account) and the escalation follows PCI DSS 8.3.4 (lock after
// 10 attempts) without letting an attacker lock a whole address out for good.
const AUTH_WINDOW_MS = 15 * 60 * 1000;
const AUTH_FAILURE_LIMIT = 10;
const AUTH_LOCK_SECONDS = [60, 300, 900, 3600];

function clientIp(request) {
  return (request.headers.get('cf-connecting-ip') || '').trim() || 'unknown';
}

function authSubject(request) {
  return `ip:${clientIp(request)}`;
}

/** Seconds this subject still has to wait, or 0 when it may try now. */
async function authWait(env, subject, now = Date.now()) {
  const row = await env.DB
    .prepare('SELECT MAX(locked_until) AS until FROM auth_failures WHERE subject = ? AND locked_until > ?')
    .bind(subject, now)
    .first();
  const until = Number(row && row.until ? row.until : 0);
  return until > now ? Math.ceil((until - now) / 1000) : 0;
}

/** Count one failed attempt; returns the new lock length in seconds, or 0. */
async function noteAuthFailure(env, subject, now = Date.now()) {
  const windowStart = Math.floor(now / AUTH_WINDOW_MS) * AUTH_WINDOW_MS;
  await env.DB
    .prepare(
      `INSERT INTO auth_failures (subject, window_start, count, locked_until) VALUES (?, ?, 1, 0)
       ON CONFLICT(subject, window_start) DO UPDATE SET count = count + 1`,
    )
    .bind(subject, windowStart)
    .run();
  const row = await env.DB
    .prepare('SELECT count FROM auth_failures WHERE subject = ? AND window_start = ?')
    .bind(subject, windowStart)
    .first();
  const count = Number(row && row.count ? row.count : 0);
  if (count < AUTH_FAILURE_LIMIT) return 0;
  const step = Math.min(
    AUTH_LOCK_SECONDS.length - 1,
    Math.floor((count - AUTH_FAILURE_LIMIT) / AUTH_FAILURE_LIMIT),
  );
  const lock = AUTH_LOCK_SECONDS[step];
  await env.DB
    .prepare('UPDATE auth_failures SET locked_until = MAX(locked_until, ?) WHERE subject = ? AND window_start = ?')
    .bind(now + lock * 1000, subject, windowStart)
    .run();
  // One row per subject per window adds up; dropping day-old rows keeps it small.
  await env.DB.prepare('DELETE FROM auth_failures WHERE window_start < ?').bind(now - 24 * 60 * 60 * 1000).run();
  return lock;
}

/**
 * A success ends the streak, so a working client is never locked out. This runs
 * on every authenticated call, so it reads first: a DELETE per request would
 * burn the write quota for the common case where there is nothing to clear.
 */
async function clearAuthFailures(env, subject) {
  const row = await env.DB.prepare('SELECT COUNT(*) AS n FROM auth_failures WHERE subject = ?').bind(subject).first();
  if (!row || Number(row.n) === 0) return;
  await env.DB.prepare('DELETE FROM auth_failures WHERE subject = ?').bind(subject).run();
}

/**
 * Append one security event. Each row carries the hash of the row before it, so
 * an edited or deleted entry breaks the chain and shows up on read. Logging is
 * best effort: a write error must not turn a successful request into a failure.
 */
async function audit(env, event) {
  try {
    const last = await env.DB.prepare('SELECT hash FROM audit_log ORDER BY seq DESC LIMIT 1').first();
    const prev = (last && last.hash) || '';
    const ts = Date.now();
    const actor = event.actor || 'anonymous';
    const outcome = event.outcome || 'ok';
    const subject = event.subject || '';
    const ip = event.ip || '';
    const detail = event.detail || '';
    const hash = await sha256(prev + '|' + [ts, actor, event.action, outcome, subject, ip, detail].join('|'));
    await env.DB
      .prepare(
        'INSERT INTO audit_log (ts, actor, action, outcome, subject, ip, detail, prev_hash, hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)',
      )
      .bind(ts, actor, event.action, outcome, subject, ip, detail, prev, hash)
      .run();
  } catch {
    // Best effort by design; the request outcome is unchanged.
  }
}

// D1 is not write-once, so the log is sealed into R2 an hour at a time. Each
// object carries the chain hashes of its first and last row plus a digest of its
// own bytes: deleting rows from D1 afterwards leaves the sealed file unchanged
// and inconsistent with the next seal, which is the visible signal.
const AUDIT_EXPORT_INTERVAL_MS = 60 * 60 * 1000;
const AUDIT_EXPORT_BATCH = 500;

async function auditExportDue(env, now = Date.now()) {
  const row = await env.DB.prepare("SELECT last_at FROM audit_export WHERE id = 'audit'").first();
  return !row || now - Number(row.last_at) >= AUDIT_EXPORT_INTERVAL_MS;
}

/** Seal the rows since the last seal. Returns null when there is nothing to do. */
async function exportAudit(env, now = Date.now()) {
  if (!env.FILES) return null;

  // Claim the hour with one conditional write, so two isolates never both seal it.
  const claim = await env.DB
    .prepare("UPDATE audit_export SET last_at = ? WHERE id = 'audit' AND last_at <= ?")
    .bind(now, now - AUDIT_EXPORT_INTERVAL_MS)
    .run();
  if (!claim.meta || Number(claim.meta.changes) !== 1) return null;

  const state = await env.DB.prepare("SELECT last_seq FROM audit_export WHERE id = 'audit'").first();
  const rows = await env.DB
    .prepare(
      'SELECT seq, ts, actor, action, outcome, subject, ip, detail, prev_hash, hash FROM audit_log WHERE seq > ? ORDER BY seq LIMIT ?',
    )
    .bind(Number(state && state.last_seq ? state.last_seq : 0), AUDIT_EXPORT_BATCH)
    .all();
  const batch = rows.results || [];
  if (!batch.length) return null;

  const body = batch.map((row) => JSON.stringify(row)).join('\n') + '\n';
  const digest = await sha256(body);
  const first = batch[0];
  const last = batch[batch.length - 1];
  const stamp = new Date(now).toISOString().slice(0, 13).replace(/[:T]/g, '');
  const key = `audit/sealed/${stamp}-${first.seq}-${last.seq}.ndjson`;

  try {
    await env.FILES.put(key, body, {
      httpMetadata: { contentType: 'application/x-ndjson' },
      customMetadata: {
        rows: String(batch.length),
        firstSeq: String(first.seq),
        lastSeq: String(last.seq),
        digest,
        firstPrevHash: String(first.prev_hash || ''),
        lastHash: String(last.hash || ''),
      },
    });
  } catch (error) {
    // Give the hour back so the next request retries instead of waiting an hour.
    await env.DB.prepare("UPDATE audit_export SET last_at = 0 WHERE id = 'audit'").run().catch(() => {});
    throw error;
  }

  await env.DB
    .prepare("UPDATE audit_export SET last_seq = ?, last_hash = ?, last_at = ? WHERE id = 'audit'")
    .bind(last.seq, last.hash, now)
    .run();

  return { key, rows: batch.length, digest };
}

// D1 keeps two weeks of log, or 40 MB of it, whichever comes first. Rows are
// only ever deleted once a seal covers them, so every deleted row already exists
// in R2.
const AUDIT_RETENTION_MS = 14 * 24 * 60 * 60 * 1000;
const AUDIT_D1_BUDGET_BYTES = 40 * 1024 * 1024;
const AUDIT_CAP_CHECK_MS = 24 * 60 * 60 * 1000;

function metaChanges(result) {
  return Number(result && result.meta && result.meta.changes ? result.meta.changes : 0);
}

/**
 * Trim D1 without breaking the chain. Only rows already shipped to R2 are
 * eligible (`seq <= audit_export.last_seq`), the age rule runs every pass and
 * the byte budget is checked once a day because counting bytes reads every row.
 */
async function pruneAuditLog(env, now = Date.now()) {
  const state = await env.DB
    .prepare("SELECT last_seq, last_cap_at FROM audit_export WHERE id = 'audit'")
    .first();
  const sealedTo = Number(state && state.last_seq ? state.last_seq : 0);
  if (sealedTo <= 0) return { aged: 0, trimmed: 0 };

  // `??` and not `||`: 0 is a legitimate override ("everything sealed is old").
  const retention = Number(env.AUDIT_RETENTION_MS ?? AUDIT_RETENTION_MS);
  const aged = metaChanges(
    await env.DB
      .prepare('DELETE FROM audit_log WHERE seq <= ? AND ts < ?')
      .bind(sealedTo, now - retention)
      .run(),
  );

  let trimmed = 0;
  if (now - Number(state.last_cap_at || 0) >= AUDIT_CAP_CHECK_MS) {
    const budget = Number(env.AUDIT_D1_BUDGET_BYTES ?? AUDIT_D1_BUDGET_BYTES);
    const stat = await env.DB
      .prepare(
        `SELECT COUNT(*) AS n, COALESCE(SUM(
           LENGTH(action) + LENGTH(outcome) + LENGTH(prev_hash) + LENGTH(hash)
           + LENGTH(COALESCE(actor, '')) + LENGTH(COALESCE(subject, ''))
           + LENGTH(COALESCE(ip, '')) + LENGTH(COALESCE(detail, '')) + 24
         ), 0) AS bytes
         FROM audit_log WHERE seq <= ?`,
      )
      .bind(sealedTo)
      .first();
    const rows = Number(stat && stat.n ? stat.n : 0);
    const bytes = Number(stat && stat.bytes ? stat.bytes : 0);

    if (rows > 0 && bytes > budget) {
      // Oldest sealed rows first, and only enough of them to get back under.
      // Rows are measured, not guessed: average payload bytes per row.
      const perRow = Math.ceil(bytes / rows);
      const excess = Math.ceil((bytes - budget) / perRow);
      trimmed = metaChanges(
        await env.DB
          .prepare(
            'DELETE FROM audit_log WHERE seq IN (SELECT seq FROM audit_log WHERE seq <= ? ORDER BY seq LIMIT ?)',
          )
          .bind(sealedTo, excess)
          .run(),
      );
    }

    await env.DB.prepare("UPDATE audit_export SET last_cap_at = ? WHERE id = 'audit'").bind(now).run();
  }

  return { aged, trimmed };
}

function paypalBase(env) {
  return env.PAYPAL_ENV === 'live' ? 'https://api-m.paypal.com' : 'https://api-m.sandbox.paypal.com';
}

async function paypalToken(env) {
  const auth = await fetch(`${paypalBase(env)}/v1/oauth2/token`, {
    method: 'POST',
    headers: {
      authorization: 'Basic ' + btoa(`${env.PAYPAL_CLIENT_ID}:${env.PAYPAL_SECRET}`),
      'content-type': 'application/x-www-form-urlencoded',
    },
    body: 'grant_type=client_credentials',
  });

  if (!auth.ok) return { ok: false };
  return { ok: true, token: (await auth.json()).access_token };
}

/**
 * Reads a subscription back from PayPal. The browser only ever tells us which
 * subscription it just approved; whether it is active, and for which plan, is
 * PayPal's answer, not the client's.
 */
async function verifySubscription(env, subscriptionId) {
  if (!env.PAYPAL_CLIENT_ID || !env.PAYPAL_SECRET || !env.PAYPAL_PRO_PLAN_ID) {
    return { ok: false, code: 'billing_unconfigured', error: 'Billing is not configured on this deployment yet.' };
  }

  try {
    const auth = await paypalToken(env);
    if (!auth.ok) return { ok: false, code: 'paypal_auth', error: 'PayPal rejected the deployment credentials.' };

    const response = await fetch(`${paypalBase(env)}/v1/billing/subscriptions/${encodeURIComponent(subscriptionId)}`, {
      headers: { authorization: `Bearer ${auth.token}` },
    });
    const subscription = await response.json().catch(() => ({}));

    if (!response.ok) {
      return {
        ok: false,
        code: 'paypal_subscription',
        error: subscription.message || `PayPal could not read that subscription (${response.status}).`,
      };
    }

    if (subscription.plan_id !== env.PAYPAL_PRO_PLAN_ID) {
      return { ok: false, code: 'paypal_plan', error: 'That subscription is for a different plan.' };
    }

    if (subscription.status !== 'ACTIVE') {
      return {
        ok: false,
        code: 'paypal_inactive',
        error: `PayPal reports that subscription as ${subscription.status || 'unknown'}.`,
      };
    }

    return { ok: true, status: subscription.status };
  } catch (error) {
    return { ok: false, code: 'paypal_unreachable', error: 'PayPal could not be reached.' };
  }
}

/** PayPal's own signature check, so a forged webhook cannot change a tier. */
async function verifyWebhook(env, request, event) {
  if (!env.PAYPAL_WEBHOOK_ID || !env.PAYPAL_CLIENT_ID || !env.PAYPAL_SECRET) return false;

  try {
    const auth = await paypalToken(env);
    if (!auth.ok) return false;

    const response = await fetch(`${paypalBase(env)}/v1/notifications/verify-webhook-signature`, {
      method: 'POST',
      headers: { authorization: `Bearer ${auth.token}`, 'content-type': 'application/json' },
      body: JSON.stringify({
        auth_algo: request.headers.get('paypal-auth-algo'),
        cert_url: request.headers.get('paypal-cert-url'),
        transmission_id: request.headers.get('paypal-transmission-id'),
        transmission_sig: request.headers.get('paypal-transmission-sig'),
        transmission_time: request.headers.get('paypal-transmission-time'),
        webhook_id: env.PAYPAL_WEBHOOK_ID,
        webhook_event: event,
      }),
    });

    if (!response.ok) return false;
    const body = await response.json();
    return body.verification_status === 'SUCCESS';
  } catch (error) {
    return false;
  }
}

async function appFromToken(request, env) {
  const token = (request.headers.get('x-aether-app') || '').trim();
  if (!token) return null;
  const hash = await sha256(token);
  return env.DB.prepare('SELECT * FROM apps WHERE token_hash = ?').bind(hash).first();
}

function parseManifest(row) {
  try {
    return JSON.parse(row.manifest);
  } catch {
    return { slug: row.slug, name: row.name, actions: [] };
  }
}

function appView(row) {
  const manifest = parseManifest(row);
  return {
    id: row.id,
    slug: row.slug,
    name: row.name,
    description: row.description || '',
    version: manifest.version || '1.0.0',
    actions: Array.isArray(manifest.actions) ? manifest.actions : [],
    online: row.last_seen ? Date.now() - row.last_seen < 20000 : false,
    lastSeen: row.last_seen,
  };
}

const SLUG = /^[a-z0-9][a-z0-9-]{1,31}$/;

async function deviceFromToken(request, env) {
  const token = (request.headers.get('x-aether-device') || '').trim();
  if (!token) return null;
  const hash = await sha256(token);
  return env.DB.prepare('SELECT * FROM devices WHERE token_hash = ?').bind(hash).first();
}

const ACTION_ID = /^[a-z0-9]{1,24}(\.[a-z0-9]{1,24}){0,2}$/;

function deviceView(row) {
  let stats = null;
  if (row.stats) {
    try {
      stats = JSON.parse(row.stats);
    } catch {
      stats = null;
    }
  }
  return {
    id: row.id,
    name: row.name,
    platform: row.platform,
    arch: row.arch,
    lastSeen: row.last_seen,
    online: row.last_seen ? Date.now() - row.last_seen < 15000 : false,
    stats,
  };
}

function commandView(row) {
  return {
    id: row.id,
    deviceId: row.device_id,
    action: row.action,
    args: parseArgs(row.args),
    status: row.status,
    output: row.output,
    createdAt: row.created_at,
    finishedAt: row.finished_at,
  };
}

/** Arguments are stored as JSON text; a malformed row is treated as absent. */
function parseArgs(raw) {
  if (!raw) return null;
  try {
    return JSON.parse(raw);
  } catch (_) {
    return null;
  }
}

async function api(request, env, url) {
  if (request.method === 'OPTIONS') return new Response(null, { status: 204, headers: CORS });

  if (!env.DB) {
    return json(
      { error: 'Database binding is missing. Provision D1 for this environment and deploy again.' },
      503,
    );
  }
  await ensureSchema(env);

  // Anything that compares a credential is throttled per client IP before the
  // comparison runs, so guessing costs time instead of being free.
  const credentialPath =
    url.pathname.startsWith('/api/accounts') ||
    url.pathname.startsWith('/api/sandbox') ||
    url.pathname === '/api/signup' ||
    url.pathname.startsWith('/api/device/');
  if (credentialPath) {
    const wait = await authWait(env, authSubject(request));
    if (wait) {
      return json(
        { error: `Too many failed attempts. Try again in ${wait}s.` },
        429,
        { 'retry-after': String(wait) },
      );
    }
  }

  /* ------------------------------------------------------------ accounts */

  // These run before `path`/`method` are bound below, so they read the request
  // directly instead of the shorthand. Both spellings of account creation land
  // on one implementation, so the signup gate and the insert exist in one place.
  if (
    (url.pathname === '/api/accounts' || url.pathname === '/api/signup') &&
    request.method === 'POST'
  ) {
    return createAccount(request, env);
  }

  if (url.pathname === '/api/accounts/me' && request.method === 'GET') {
    const account = await accountFromToken(request, env);
    if (!account) return json({ error: 'Unknown account key.' }, 401);

    const links = await env.DB
      .prepare(
        'SELECT w.id, w.name, w.created_at, w.sandbox, w.expires_at FROM account_workspaces aw JOIN workspaces w ON w.id = aw.workspace_id WHERE aw.account_id = ? ORDER BY aw.created_at',
      )
      .bind(account.id)
      .all();

    const workspaces = [];
    for (const row of links.results || []) {
      const devices = await env.DB
        .prepare('SELECT COUNT(*) AS n FROM devices WHERE workspace_id = ?')
        .bind(row.id)
        .first();
      const apps = await env.DB
        .prepare('SELECT COUNT(*) AS n FROM apps WHERE workspace_id = ?')
        .bind(row.id)
        .first();
      workspaces.push({
        id: row.id,
        name: row.name,
        devices: devices ? devices.n : 0,
        apps: apps ? apps.n : 0,
        sandbox: Boolean(row.sandbox),
        expiresAt: row.expires_at || null,
      });
    }

    const tier = TIERS[account.tier] || TIERS.free;
    return json({
      account: { id: account.id, name: account.name, tier: account.tier, createdAt: account.created_at },
      plan: tier,
      workspaces,
    });
  }

  /* -------------------------------------------------- device login (CLI) */

  // `curl … | bash` cannot hold a signing key, so the installer asks for a
  // short-lived device code, sends the human to a page to approve it, and polls
  // until it can collect a workspace key. The polling secret never appears on
  // screen; only the 8-character user code does.
  if (url.pathname === '/api/device/code' && request.method === 'POST') {
    const now = Date.now();
    const code = `aethdc_${randomHex(32)}`;
    const userCode = randomHex(3).toUpperCase();
    const expiresIn = 900;

    await env.DB.prepare('DELETE FROM device_codes WHERE expires_at < ?').bind(now).run();
    await env.DB
      .prepare(
        'INSERT INTO device_codes (code_hash, user_code, status, created_at, expires_at) VALUES (?, ?, ?, ?, ?)',
      )
      .bind(await sha256(code), userCode, 'pending', now, now + expiresIn * 1000)
      .run();

    return json(
      {
        code,
        userCode,
        expiresIn,
        verifyUrl: `${url.origin}/device?code=${userCode}`,
        interval: 2,
      },
      201,
    );
  }

  // Approved from the browser, signed in with the account key. A device code
  // mints a NEW workspace so an existing machine's key is never rotated out
  // from under it.
  if (url.pathname === '/api/device/approve' && request.method === 'POST') {
    const account = await accountFromToken(request, env);
    if (!account) return json({ error: 'Unknown account key.' }, 401);

    const body = await readJson(request);
    const userCode = String(body.userCode || '').trim().toUpperCase();
    if (!userCode) return json({ error: 'Missing code.' }, 400);

    const row = await env.DB
      .prepare("SELECT * FROM device_codes WHERE user_code = ? AND status = 'pending'")
      .bind(userCode)
      .first();
    if (!row) return json({ error: 'That code is not valid or has already been used.' }, 404);
    if (row.expires_at < Date.now()) return json({ error: 'That code has expired. Run the installer again.' }, 410);

    // A machine either gets a new workspace or joins one the account already has,
    // picked on the approval page — including the sandbox, which is wiped here so
    // every pairing starts from nothing.
    const wantedId = String(body.workspaceId || '');
    const wantsSandbox = body.sandbox === true;
    let target = null;
    if (wantsSandbox || wantedId) {
      target = await env.DB
        .prepare(
          wantsSandbox
            ? 'SELECT w.* FROM workspaces w JOIN account_workspaces aw ON aw.workspace_id = w.id WHERE aw.account_id = ? AND w.sandbox = 1'
            : 'SELECT w.* FROM workspaces w JOIN account_workspaces aw ON aw.workspace_id = w.id WHERE aw.account_id = ? AND w.id = ?',
        )
        .bind(...(wantsSandbox ? [account.id] : [account.id, wantedId]))
        .first();
      if (!target) {
        return json(
          { error: wantsSandbox ? 'This account has no sandbox.' : 'That workspace is not on this account.' },
          404,
        );
      }
    }

    let workspaceId;
    let name;
    let workspaceKey;
    if (target) {
      // Pairing hands out the only copy of a key, so the workspace gets a new one;
      // a machine still holding the old key has to pair again.
      workspaceId = target.id;
      name = target.name;
      if (target.sandbox) {
        workspaceKey = (await startSandboxPairing(env, target)).apiKey;
      } else {
        workspaceKey = `aeth_${randomHex(24)}`;
        await env.DB
          .prepare('UPDATE workspaces SET key_hash = ? WHERE id = ?')
          .bind(await sha256(workspaceKey), workspaceId)
          .run();
      }
    } else {
      const tier = TIERS[account.tier] || TIERS.free;
      const owned = await env.DB
        .prepare('SELECT COUNT(*) AS n FROM account_workspaces WHERE account_id = ?')
        .bind(account.id)
        .first();
      if (owned && owned.n >= tier.workspaces) {
        return json({ error: `Your plan allows ${tier.workspaces} workspace(s).` }, 402);
      }

      name = String(body.name || '').trim().slice(0, 60) || 'Self-hosted';
      workspaceId = randomHex(8);
      workspaceKey = `aeth_${randomHex(24)}`;

      await env.DB
        .prepare('INSERT INTO workspaces (id, name, key_hash, created_at) VALUES (?, ?, ?, ?)')
        .bind(workspaceId, name, await sha256(workspaceKey), Date.now())
        .run();
      await env.DB
        .prepare('INSERT INTO account_workspaces (account_id, workspace_id, created_at) VALUES (?, ?, ?)')
        .bind(account.id, workspaceId, Date.now())
        .run();
    }

    await env.DB
      .prepare(
        "UPDATE device_codes SET status = 'approved', account_id = ?, workspace_id = ?, workspace_key = ?, workspace_name = ?, approved_at = ? WHERE code_hash = ?",
      )
      .bind(account.id, workspaceId, workspaceKey, name, Date.now(), row.code_hash)
      .run();

    await clearAuthFailures(env, authSubject(request));
    await audit(env, {
      action: 'device.approve',
      outcome: 'ok',
      actor: account.id,
      subject: workspaceId,
      ip: clientIp(request),
      detail: name,
    });

    // The key goes back to the approving browser so the page can show the command
    // when the terminal is not the machine being set up.
    return json({
      ok: true,
      workspace: { id: workspaceId, name, sandbox: Boolean(target && target.sandbox) },
      apiKey: workspaceKey,
    });
  }

  // Polled by the installer. Single use: the row is deleted once collected.
  if (url.pathname === '/api/device/token' && request.method === 'POST') {
    const body = await readJson(request);
    const code = String(body.code || '').trim();
    if (!code) return json({ error: 'Missing code.' }, 400);

    const codeHash = await sha256(code);
    const row = await env.DB.prepare('SELECT * FROM device_codes WHERE code_hash = ?').bind(codeHash).first();
    if (!row) return json({ error: 'Unknown or already-used code.' }, 410);
    if (row.status !== 'approved') {
      if (row.expires_at < Date.now()) return json({ error: 'Code expired.' }, 410);
      return json({ status: 'pending', interval: 2 }, 202);
    }

    await env.DB.prepare('DELETE FROM device_codes WHERE code_hash = ?').bind(codeHash).run();
    return json({
      status: 'approved',
      workspaceKey: row.workspace_key,
      workspace: { id: row.workspace_id, name: row.workspace_name },
    });
  }

  /* ------------------------------------------------------------ billing */

  // Plans and the public PayPal client id. The secret never leaves the Worker.
  if (url.pathname === '/api/accounts/billing' && request.method === 'GET') {
    const account = await accountFromToken(request, env);
    if (!account) return json({ error: 'Unknown account key.' }, 401);

    return json({
      tier: account.tier,
      plans: Object.values(TIERS).map((tier) => ({
        id: tier.id,
        label: tier.label,
        price: tier.price || { usd: 0, currency: 'USD', period: 'month' },
        workspaces: tier.workspaces,
        devices: tier.devices,
        uploads: { files: tier.uploads, bytes: tier.uploadBytes },
        includes: tier.includes,
      })),
      paypal: {
        // A subscription needs three things: credentials, and a plan created in
        // the PayPal dashboard. Without the plan id there is nothing to sell.
        configured: Boolean(env.PAYPAL_CLIENT_ID && env.PAYPAL_SECRET && env.PAYPAL_PRO_PLAN_ID),
        clientId: env.PAYPAL_CLIENT_ID || null,
        planId: env.PAYPAL_PRO_PLAN_ID || null,
        currency: 'USD',
        environment: env.PAYPAL_ENV === 'live' ? 'live' : 'sandbox',
      },
    });
  }

  // Called after the browser finishes the subscription approval. PayPal is the
  // only source of truth: the client says which subscription, never whether it
  // is paid, active, or for which plan.
  if (url.pathname === '/api/accounts/billing/confirm' && request.method === 'POST') {
    const account = await accountFromToken(request, env);
    if (!account) return json({ error: 'Unknown account key.' }, 401);

    const body = await readJson(request);
    const subscriptionId = String(body.subscriptionId || '').trim();
    const planId = String(body.plan || '').trim();

    if (!subscriptionId) return json({ error: 'Missing subscriptionId.' }, 400);
    if (!TIERS[planId] || planId === 'free') return json({ error: 'Unknown plan.' }, 400);

    const verified = await verifySubscription(env, subscriptionId);
    if (!verified.ok) return json({ error: verified.error, code: verified.code }, 402);

    await env.DB.prepare(SUBSCRIPTIONS_SCHEMA).run();

    // The subscription id is the key: replaying a real one links once, and it
    // can never be attached to a second account.
    const recorded = await env.DB
      .prepare(
        'INSERT OR IGNORE INTO subscriptions (id, account_id, plan, status, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?)',
      )
      .bind(subscriptionId, account.id, planId, verified.status, Date.now(), Date.now())
      .run();

    if (!recorded.meta || recorded.meta.changes !== 1) {
      return json({ error: 'That subscription is already linked to an account.', code: 'already_used' }, 409);
    }

    await env.DB.prepare('UPDATE accounts SET tier = ? WHERE id = ?').bind(planId, account.id).run();

    return json({
      account: { id: account.id, name: account.name, tier: planId },
      plan: TIERS[planId],
      subscription: { id: subscriptionId, status: verified.status },
    });
  }

  /**
   * Renewals, cancellations and expiries arrive here, not through the browser.
   * Without this a cancelled subscription would keep its tier forever.
   */
  if (url.pathname === '/api/paypal/webhook' && request.method === 'POST') {
    const raw = await request.text();
    const event = (() => {
      try {
        return JSON.parse(raw);
      } catch {
        return null;
      }
    })();
    if (!event) return json({ error: 'Invalid JSON.' }, 400);

    const verified = await verifyWebhook(env, request, event);
    if (!verified) return json({ error: 'Signature verification failed.' }, 400);

    const subscriptionId = event.resource && event.resource.id ? event.resource.id : null;
    if (!subscriptionId) return json({ received: true });

    const map = {
      'BILLING.SUBSCRIPTION.ACTIVATED': 'ACTIVE',
      'BILLING.SUBSCRIPTION.SUSPENDED': 'SUSPENDED',
      'BILLING.SUBSCRIPTION.CANCELLED': 'CANCELLED',
      'BILLING.SUBSCRIPTION.EXPIRED': 'EXPIRED',
    };
    const status = map[event.event_type];
    if (!status) return json({ received: true });

    await env.DB.prepare(SUBSCRIPTIONS_SCHEMA).run();

    const row = await env.DB
      .prepare('SELECT * FROM subscriptions WHERE id = ?')
      .bind(subscriptionId)
      .first();
    if (!row) return json({ received: true });

    await env.DB
      .prepare('UPDATE subscriptions SET status = ?, updated_at = ? WHERE id = ?')
      .bind(status, Date.now(), subscriptionId)
      .run();

    // Only an active subscription keeps Pro; anything else drops to free.
    const tier = status === 'ACTIVE' ? row.plan : 'free';
    await env.DB.prepare('UPDATE accounts SET tier = ? WHERE id = ?').bind(tier, row.account_id).run();

    return json({ received: true });
  }

  if (url.pathname === '/api/accounts/workspaces' && request.method === 'POST') {
    const account = await accountFromToken(request, env);
    if (!account) return json({ error: 'Unknown account key.' }, 401);

    // Entitlement, enforced rather than displayed.
    const used = await env.DB
      .prepare('SELECT COUNT(*) AS n FROM account_workspaces WHERE account_id = ?')
      .bind(account.id)
      .first();
    const cap = (TIERS[account.tier] || TIERS.free).workspaces;
    if ((used ? used.n : 0) >= cap) {
      return json(
        { error: `Workspace limit reached: the ${account.tier} tier allows ${cap}.`, code: 'tier_limit' },
        402,
      );
    }

    const body = await readJson(request);
    const name = String(body.name || '').trim().slice(0, 60) || 'Workspace';
    const id = randomHex(8);
    const apiKey = `aeth_${randomHex(24)}`;
    const now = Date.now();

    await env.DB
      .prepare('INSERT INTO workspaces (id, name, key_hash, created_at) VALUES (?, ?, ?, ?)')
      .bind(id, name, await sha256(apiKey), now)
      .run();
    await env.DB
      .prepare('INSERT INTO account_workspaces (account_id, workspace_id, created_at) VALUES (?, ?, ?)')
      .bind(account.id, id, now)
      .run();

    return json({ workspace: { id, name }, apiKey }, 201);
  }

  if (url.pathname === '/api/accounts' && request.method === 'DELETE') {
    const account = await accountFromToken(request, env);
    if (!account) return json({ error: 'Unknown account key.' }, 401);

    // Deleting the account deletes what it owns. Detaching the workspaces would
    // leave unreachable data behind with no owner to clean it up.
    const deletedWorkspaces = await deleteAccount(env, account.id);
    await audit(env, {
      action: 'account.delete',
      outcome: 'ok',
      actor: account.id,
      subject: account.id,
      ip: clientIp(request),
      detail: `${deletedWorkspaces} workspace(s)`,
    });
    return json({ ok: true, deletedWorkspaces });
  }

  /* ------------------------------------------------------------ sandbox */

  // A sandbox is an ordinary workspace flagged `sandbox = 1` with an expiry: the
  // same key model and the same row scoping, but disposable, so an agent can be
  // pointed at it without touching a real workspace. One per account, and it does
  // not count against the plan's workspace allowance.
  if (url.pathname === '/api/sandbox' && request.method === 'POST') {
    const account = await accountFromToken(request, env);
    if (!account) return json({ error: 'Unknown account key.' }, 401);

    const existing = await env.DB
      .prepare(
        'SELECT w.id, w.name, w.expires_at FROM workspaces w JOIN account_workspaces aw ON aw.workspace_id = w.id WHERE aw.account_id = ? AND w.sandbox = 1',
      )
      .bind(account.id)
      .first();

    if (existing && Number(existing.expires_at || 0) > Date.now()) {
      return json(
        {
          error: 'You already have a sandbox. Reset or delete it first.',
          workspace: { id: existing.id, name: existing.name, expiresAt: existing.expires_at },
        },
        409,
      );
    }
    // An expired one is swept here rather than waiting for the hourly tick.
    if (existing) await deleteWorkspace(env, existing.id);

    const body = await readJson(request);
    const name = String(body.name || '').trim().slice(0, 48) || 'Sandbox';
    const id = randomHex(8);
    const apiKey = `aeth_${randomHex(24)}`;
    const expiresAt = Date.now() + SANDBOX_TTL_MS;

    await env.DB
      .prepare(
        'INSERT INTO workspaces (id, name, key_hash, created_at, sandbox, expires_at) VALUES (?, ?, ?, ?, 1, ?)',
      )
      .bind(id, name, await sha256(apiKey), Date.now(), expiresAt)
      .run();
    await env.DB
      .prepare('INSERT INTO account_workspaces (account_id, workspace_id, created_at) VALUES (?, ?, ?)')
      .bind(account.id, id, Date.now())
      .run();

    await audit(env, {
      action: 'sandbox.create',
      outcome: 'ok',
      actor: account.id,
      subject: id,
      ip: clientIp(request),
      detail: name,
    });

    return json({ workspace: { id, name, sandbox: true, expiresAt }, apiKey }, 201);
  }

  // Reset keeps the key, so an already-paired app does not have to be set up again.
  if (url.pathname === '/api/sandbox/reset' && request.method === 'POST') {
    const body = await readJson(request);
    const target = await sandboxFor(request, env, String(body.workspaceId || ''));
    if (!target) return json({ error: 'No sandbox for that key or workspace id.' }, 404);

    const { workspace, actor } = target;
    await wipeWorkspace(env, workspace.id);
    const expiresAt = Date.now() + SANDBOX_TTL_MS;
    await env.DB.prepare('UPDATE workspaces SET expires_at = ? WHERE id = ?').bind(expiresAt, workspace.id).run();
    await audit(env, {
      action: 'sandbox.reset',
      outcome: 'ok',
      actor,
      subject: workspace.id,
      ip: clientIp(request),
    });
    return json({ ok: true, expiresAt });
  }

  if (url.pathname === '/api/sandbox' && request.method === 'DELETE') {
    const target = await sandboxFor(request, env, String(url.searchParams.get('workspaceId') || ''));
    if (!target) return json({ error: 'No sandbox for that key or workspace id.' }, 404);

    const { workspace, actor } = target;
    await deleteWorkspace(env, workspace.id);
    await audit(env, {
      action: 'sandbox.delete',
      outcome: 'ok',
      actor,
      subject: workspace.id,
      ip: clientIp(request),
    });
    return json({ ok: true });
  }

  // Pairing is the start of a session: wipe what the last one left behind and
  // hand out a fresh key, so a machine paired before cannot reconnect.
  if (url.pathname === '/api/sandbox/pair' && request.method === 'POST') {
    const body = await readJson(request);
    const target = await sandboxFor(request, env, String(body.workspaceId || ''));
    if (!target) return json({ error: 'No sandbox for that key or workspace id.' }, 404);

    const { workspace, actor } = target;
    const { apiKey, expiresAt } = await startSandboxPairing(env, workspace);
    await audit(env, {
      action: 'sandbox.pair',
      outcome: 'ok',
      actor,
      subject: workspace.id,
      ip: clientIp(request),
    });
    return json({ workspace: { id: workspace.id, name: workspace.name, sandbox: true, expiresAt }, apiKey });
  }

  if (url.pathname === '/api/accounts/integrations' && request.method === 'GET') {
    const account = await accountFromToken(request, env);
    if (!account) return json({ error: 'Unknown account key.' }, 401);

    const rows = await env.DB
      .prepare(
        'SELECT a.*, w.name AS workspace_name FROM apps a JOIN account_workspaces aw ON aw.workspace_id = a.workspace_id JOIN workspaces w ON w.id = a.workspace_id WHERE aw.account_id = ? ORDER BY a.created_at',
      )
      .bind(account.id)
      .all();

    return json({
      integrations: (rows.results || []).map((row) => ({
        ...appView(row),
        workspace: row.workspace_name,
      })),
    });
  }

  const path = url.pathname;
  const method = request.method;

  /* -------------------------------------------------------------- admin */

  // Operational view for the deployment owner, so an account whose key was lost
  // is still findable and removable. Disabled unless ADMIN_TOKEN is set.
  if (path.startsWith('/api/admin/')) {
    if (!env.ADMIN_TOKEN) return json({ error: 'Not found.' }, 404);
    const supplied = (request.headers.get('x-aether-admin') || '').trim();
    if (!(await tokenMatches(supplied, env.ADMIN_TOKEN))) return json({ error: 'Not found.' }, 404);

    if (path === '/api/admin/accounts' && method === 'GET') {
      const rows = await env.DB
        .prepare(
          'SELECT a.id, a.name, a.tier, a.created_at, (SELECT COUNT(*) FROM account_workspaces w WHERE w.account_id = a.id) AS workspaces FROM accounts a ORDER BY a.created_at',
        )
        .all();
      return json({
        accounts: (rows.results || []).map((row) => ({
          id: row.id,
          name: row.name,
          tier: row.tier,
          createdAt: row.created_at,
          workspaces: row.workspaces,
        })),
      });
    }

    const target = path.match(/^\/api\/admin\/accounts\/([a-f0-9]{16})$/);
    if (target && method === 'DELETE') {
      const deletedWorkspaces = await deleteAccount(env, target[1]);
      await audit(env, {
        action: 'account.delete',
        outcome: 'ok',
        actor: 'admin',
        subject: target[1],
        ip: clientIp(request),
        detail: `${deletedWorkspaces} workspace(s)`,
      });
      return json({ ok: true, deletedWorkspaces });
    }

    // Newest first, with the chain hashes, so a broken chain is visible here.
    if (path === '/api/admin/audit' && method === 'GET') {
      const rows = await env.DB
        .prepare(
          'SELECT seq, ts, actor, action, outcome, subject, ip, detail, prev_hash, hash FROM audit_log ORDER BY seq DESC LIMIT 100',
        )
        .all();
      return json({ entries: rows.results || [] });
    }

    if (path === '/api/admin/audit/prune' && method === 'POST') {
      const result = await pruneAuditLog(env);
      await audit(env, {
        action: 'audit.prune',
        outcome: 'ok',
        actor: 'admin',
        ip: clientIp(request),
        detail: `aged ${result.aged}, cap ${result.trimmed}`,
      });
      return json({ ok: true, ...result });
    }

    // The sealed hourly files, newest last: key, size and upload time only.
    if (path === '/api/admin/audit/exports' && method === 'GET') {
      if (!env.FILES) return json({ exports: [] });
      const list = await env.FILES.list({ prefix: 'audit/sealed/', limit: 100 });
      return json({
        exports: (list.objects || []).map((object) => ({
          key: object.key,
          size: object.size,
          uploaded: object.uploaded,
        })),
      });
    }

    return json({ error: 'Not found.' }, 404);
  }

  /* ------------------------------------------------------------ health */

  if (path === '/api/health') {
    return json({ ok: true, version: VERSION, db: true, time: Date.now() });
  }

  /* -------------------------------------------------------- workspace */

  if (path === '/api/workspaces' && method === 'POST') {
    const body = await readJson(request);
    const name = String(body.name || 'My Workspace').trim().slice(0, 48) || 'My Workspace';
    const id = randomHex(8);
    const apiKey = `aeth_${randomHex(24)}`;
    await env.DB
      .prepare('INSERT INTO workspaces (id, name, key_hash, created_at) VALUES (?, ?, ?, ?)')
      .bind(id, name, await sha256(apiKey), Date.now())
      .run();
    return json({ workspace: { id, name }, apiKey }, 201);
  }

  /* ------------------------------------------------- agent (no user key) */

  if (path === '/api/agent/register' && method === 'POST') {
    const body = await readJson(request);
    const key = String(body.workspaceKey || '').trim();
    const workspace = key.startsWith('aeth_')
      ? await env.DB.prepare('SELECT * FROM workspaces WHERE key_hash = ?').bind(await sha256(key)).first()
      : null;
    if (!workspace) return json({ error: 'Unknown workspace key.' }, 401);

    const name = String(body.name || 'host').trim().slice(0, 48) || 'host';
    const platform = String(body.platform || '').slice(0, 24);
    const arch = String(body.arch || '').slice(0, 24);
    const deviceToken = `aethd_${randomHex(24)}`;
    const tokenHash = await sha256(deviceToken);

    const existing = await env.DB
      .prepare('SELECT id FROM devices WHERE workspace_id = ? AND name = ?')
      .bind(workspace.id, name)
      .first();

    // Machine cap, counted across every workspace the account owns. Re-registering
    // a machine that already exists is always allowed, so a full account can still
    // reconnect its own agents.
    if (!existing) {
      const link = await env.DB
        .prepare('SELECT account_id FROM account_workspaces WHERE workspace_id = ?')
        .bind(workspace.id)
        .first();
      if (link) {
        const owner = await env.DB
          .prepare('SELECT tier FROM accounts WHERE id = ?')
          .bind(link.account_id)
          .first();
        const cap = (TIERS[owner.tier] || TIERS.free).devices;
        const used = await env.DB
          .prepare(
            'SELECT COUNT(*) AS n FROM devices d JOIN account_workspaces aw ON aw.workspace_id = d.workspace_id WHERE aw.account_id = ?',
          )
          .bind(link.account_id)
          .first();
        if ((used ? used.n : 0) >= cap) {
          return json(
            { error: `Machine limit reached: the ${owner.tier} tier allows ${cap}.`, code: 'tier_limit' },
            402,
          );
        }
      }
    }

    let deviceId;
    if (existing) {
      deviceId = existing.id;
      await env.DB
        .prepare('UPDATE devices SET token_hash = ?, platform = ?, arch = ?, last_seen = ? WHERE id = ?')
        .bind(tokenHash, platform, arch, Date.now(), deviceId)
        .run();
    } else {
      deviceId = randomHex(8);
      await env.DB
        .prepare(
          'INSERT INTO devices (id, workspace_id, name, platform, arch, token_hash, last_seen, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)',
        )
        .bind(deviceId, workspace.id, name, platform, arch, tokenHash, Date.now(), Date.now())
        .run();
    }

    return json({
      deviceId,
      deviceToken,
      workspace: { id: workspace.id, name: workspace.name },
    }, 201);
  }

  if (path === '/api/agent/poll' && method === 'POST') {
    const device = await deviceFromToken(request, env);
    if (!device) return json({ error: 'Unknown device token.' }, 401);

    const body = await readJson(request);
    const now = Date.now();
    const stats = body.stats ? JSON.stringify(body.stats).slice(0, 20000) : device.stats;
    await env.DB
      .prepare('UPDATE devices SET stats = ?, last_seen = ? WHERE id = ?')
      .bind(stats, now, device.id)
      .run();

    const queued = await env.DB
      .prepare("SELECT * FROM commands WHERE device_id = ? AND status = 'queued' ORDER BY created_at LIMIT 8")
      .bind(device.id)
      .all();

    const rows = queued.results || [];
    if (rows.length) {
      const statement = env.DB.prepare("UPDATE commands SET status = 'running' WHERE id = ?");
      await env.DB.batch(rows.map((row) => statement.bind(row.id)));
    }

    return json({
      ok: true,
      serverTime: now,
      device: { id: device.id, name: device.name },
      commands: rows.map((row) => ({ id: row.id, action: row.action, args: parseArgs(row.args) })),
    });
  }

  /* ------------------------------------------------------------ webhooks */

  const WEBHOOK_TIMEOUT = 4000;

  /**
   * The one place that knows how to speak webhook: POST the payload and report
   * what came back. Both the real delivery and the /test route go through here,
   * so "test" exercises the same code path the finished command does.
   */
  async function postWebhook(url, payload, timeoutMs = WEBHOOK_TIMEOUT) {
    const started = Date.now();
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      const response = await fetch(url, {
        method: 'POST',
        headers: { 'content-type': 'application/json', 'user-agent': 'Aether-Webhook/1' },
        body: JSON.stringify(payload),
        signal: controller.signal,
      });
      const received = await response.text().catch(() => '');
      return {
        ok: response.ok,
        status: response.status,
        ms: Date.now() - started,
        received: received.slice(0, 600),
      };
    } catch (error) {
      return { ok: false, status: 0, ms: Date.now() - started, error: String(error) };
    } finally {
      clearTimeout(timer);
    }
  }

  /**
   * POST a finished command to the workspace's webhook, if it has one. Errors are
   * swallowed on purpose: a dead endpoint must never fail the agent's result.
   * The cap keeps a hanging endpoint from stalling the poll cycle.
   */
  async function notifyWebhook(env, workspaceId, payload) {
    try {
      const row = await env.DB
        .prepare('SELECT url FROM webhooks WHERE workspace_id = ?')
        .bind(workspaceId)
        .first();
      if (!row || !row.url) return;
      const result = await postWebhook(row.url, payload);
      if (!result.ok) console.log('webhook delivery failed:', result.status, result.error || '');
    } catch (error) {
      console.log('webhook delivery failed:', String(error));
    }
  }

  if (path === '/api/agent/result' && method === 'POST') {
    const device = await deviceFromToken(request, env);
    if (!device) return json({ error: 'Unknown device token.' }, 401);

    const body = await readJson(request);
    const commandId = String(body.commandId || '');
    const output = String(body.output || '').slice(0, 12000);
    const status = body.ok ? 'done' : 'error';

    const finishedAt = Date.now();
    await env.DB
      .prepare('UPDATE commands SET status = ?, output = ?, finished_at = ? WHERE id = ? AND device_id = ?')
      .bind(status, output, finishedAt, commandId, device.id)
      .run();

    const done = await env.DB
      .prepare('SELECT action FROM commands WHERE id = ? AND device_id = ?')
      .bind(commandId, device.id)
      .first();

    await notifyWebhook(env, device.workspace_id, {
      event: 'command.finished',
      commandId,
      action: done ? done.action : null,
      status,
      ok: Boolean(body.ok),
      output,
      device: { id: device.id, name: device.name },
      finishedAt,
    });

    return json({ ok: true });
  }

  /* ------------------------------------------ capability providers */

  if (path === '/api/apps/poll' && method === 'POST') {
    const app = await appFromToken(request, env);
    if (!app) return json({ error: 'Unknown app token.' }, 401);
    const now = Date.now();
    await env.DB.prepare('UPDATE apps SET last_seen = ? WHERE id = ?').bind(now, app.id).run();

    const queued = await env.DB
      .prepare("SELECT * FROM app_jobs WHERE app_id = ? AND status = 'queued' ORDER BY created_at LIMIT 8")
      .bind(app.id)
      .all();
    const rows = queued.results || [];
    if (rows.length) {
      const statement = env.DB.prepare("UPDATE app_jobs SET status = 'running' WHERE id = ?");
      await env.DB.batch(rows.map((row) => statement.bind(row.id)));
    }
    return json({
      ok: true,
      app: { id: app.id, slug: app.slug },
      jobs: rows.map((row) => ({
        id: row.id,
        action: row.action,
        input: row.input ? JSON.parse(row.input) : {},
      })),
    });
  }

  if (path === '/api/apps/result' && method === 'POST') {
    const app = await appFromToken(request, env);
    if (!app) return json({ error: 'Unknown app token.' }, 401);
    const body = await readJson(request);
    await env.DB
      .prepare('UPDATE app_jobs SET status = ?, output = ?, finished_at = ? WHERE id = ? AND app_id = ?')
      .bind(
        body.ok ? 'done' : 'error',
        String(body.output || '').slice(0, 12000),
        Date.now(),
        String(body.jobId || ''),
        app.id,
      )
      .run();
    return json({ ok: true });
  }

  /* ---------------------------------------------------------- releases */

  // Public on purpose: a client checking whether it is current has no workspace
  // key yet, and the answer is not secret.
  if (path === '/api/version' && method === 'GET') {
    return json({
      app: 'aether-control',
      version: '2.0',
      channel: 'debug',
      minVersion: '2.0',
      notes: 'Control app 2.0: cloud pairing stays connected while no host is online.',
      install: '/install.sh',
    });
  }

  /* --------------------------------------------------------- user API */

  const workspace = await workspaceFromKey(request, env);
  if (!workspace) return json({ error: 'Missing or invalid X-Aether-Key.' }, 401);

  /* ---------------------------------------------------------- activity */

  // One merged timeline of what actually happened here: commands run, files
  // stored, machines that joined. Read straight from the rows, so there is
  // nothing invented to animate.
  if (path === '/api/activity' && method === 'GET') {
    const limit = 24;
    await env.DB.prepare(UPLOAD_SCHEMA).run();

    const [commands, uploads, devices] = await Promise.all([
      env.DB
        .prepare('SELECT id, action, status, device_id, created_at FROM commands WHERE workspace_id = ? ORDER BY created_at DESC LIMIT ?')
        .bind(workspace.id, limit)
        .all(),
      env.DB
        .prepare('SELECT id, bytes, type, created_at FROM uploads WHERE workspace_id = ? ORDER BY created_at DESC LIMIT ?')
        .bind(workspace.id, limit)
        .all(),
      env.DB
        .prepare('SELECT id, name, platform, created_at, last_seen FROM devices WHERE workspace_id = ? ORDER BY created_at DESC LIMIT ?')
        .bind(workspace.id, limit)
        .all(),
    ]);

    const events = [];

    for (const row of commands.results || []) {
      events.push({
        kind: 'command',
        id: row.id,
        action: row.action,
        status: row.status,
        deviceId: row.device_id,
        at: row.created_at,
      });
    }

    for (const row of uploads.results || []) {
      events.push({ kind: 'upload', id: row.id, bytes: row.bytes, type: row.type, at: row.created_at });
    }

    for (const row of devices.results || []) {
      events.push({
        kind: 'device',
        id: row.id,
        name: row.name,
        platform: row.platform,
        at: row.created_at,
        lastSeen: row.last_seen,
      });
    }

    events.sort((a, b) => (b.at || 0) - (a.at || 0));
    return json({ events: events.slice(0, limit), generatedAt: Date.now() });
  }

  /* ----------------------------------------------------------- uploads */

  // Server-side enforcement of the 10 MB cap. The app checks first so the user
  // gets an instant answer, but a client can be old, patched or simply not
  // ours, so this is the check that actually holds.
  if (path === '/api/uploads' && method === 'POST') {
    if (!env.FILES) {
      return json({ error: 'Upload storage is not provisioned for this deployment.' }, 503);
    }

    const limit = 10 * 1024 * 1024;

    // Checked before the body is touched, so an oversized upload is refused
    // without pulling it into memory.
    const declared = Number(request.headers.get('content-length') || '0');
    if (declared > limit) {
      return json(
        { error: `That image is ${megabytes(declared)}. The limit is 10 MB.`, code: 'too_large', limit },
        413,
      );
    }

    const type = (request.headers.get('content-type') || '').split(';')[0].trim().toLowerCase();
    if (!type.startsWith('image/')) {
      return json({ error: 'Send the image bytes with an image/* content type.', code: 'not_an_image' }, 415);
    }

    // Content-Length can be missing or understated, so the bytes are the truth.
    const body = await request.arrayBuffer();
    if (body.byteLength > limit) {
      return json(
        { error: `That image is ${megabytes(body.byteLength)}. The limit is 10 MB.`, code: 'too_large', limit },
        413,
      );
    }
    if (body.byteLength === 0) return json({ error: 'Empty body.' }, 400);

    await env.DB.prepare(UPLOAD_SCHEMA).run();

    await env.DB.prepare(UPLOAD_SCHEMA_EXTRA).run();

    const account = await accountForWorkspace(env, workspace.id);
    const accountId = account ? account.id : null;
    const quota = quotaFor(account);
    const now = Date.now();
    const cutoff = now - RESERVATION_TTL;

    // A claim left behind by a request that died is not real usage.
    await env.DB.prepare('DELETE FROM upload_reservations WHERE created_at < ?').bind(cutoff).run();

    // Claim first, then store. The old code read usage and wrote afterwards,
    // which meant two simultaneous uploads could both read the same numbers,
    // both find room, and both store past the ceiling. The conditional INSERT
    // is now the only place the decision is made: it inserts one row or none,
    // atomically, for the workspace and the account together.
    const reservationId = 'rsv_' + randomHex(8);
    const claim = await env.DB
      .prepare(UPLOAD_RESERVE)
      .bind(
        reservationId, workspace.id, accountId, body.byteLength, now,
        workspace.id, workspace.id, cutoff, quota.workspace.uploads,
        workspace.id, workspace.id, cutoff, body.byteLength, quota.workspace.bytes,
        accountId,
        accountId, accountId, cutoff, quota.account.uploads,
        accountId, accountId, cutoff, body.byteLength, quota.account.bytes,
      )
      .run();

    if (!claim.meta || claim.meta.changes !== 1) {
      const usage = await uploadUsage(env, workspace.id, cutoff);
      const accountUsage = await accountUploadUsage(env, account, cutoff);

      const workspaceFull =
        usage.uploads >= quota.workspace.uploads ||
        usage.bytes + body.byteLength > quota.workspace.bytes;

      const detail = workspaceFull
        ? {
            error: `This workspace has ${usage.uploads} of ${quota.workspace.uploads} uploads and has used ${megabytes(usage.bytes)} of ${megabytes(quota.workspace.bytes)}. That image is ${megabytes(body.byteLength)}. Delete an upload to make room.`,
            scope: 'workspace',
          }
        : {
            error: `This account has used ${megabytes(accountUsage.bytes)} of ${megabytes(quota.account.bytes)} across its workspaces. Adding workspaces does not raise this ceiling. Delete an upload or upgrade the plan.`,
            scope: 'account',
          };

      return json(
        {
          ...detail,
          code: 'upload_quota',
          limit: quota,
          usage: { workspace: usage, account: accountUsage },
        },
        413,
      );
    }

    const id = 'up_' + randomHex(8);
    const objectKey = `${workspace.id}/${id}`;

    try {
      await env.FILES.put(objectKey, body, { httpMetadata: { contentType: type } });
      await env.DB
        .prepare('INSERT INTO uploads (id, workspace_id, object_key, bytes, type, created_at) VALUES (?, ?, ?, ?, ?, ?)')
        .bind(id, workspace.id, objectKey, body.byteLength, type, now)
        .run();
    } catch (error) {
      // The claim must not outlive a failed store, or the workspace quietly
      // loses room it never used. The object is removed too, best effort.
      await env.DB.prepare('DELETE FROM upload_reservations WHERE id = ?').bind(reservationId).run();
      await env.FILES.delete(objectKey).catch(() => {});
      return json({ error: 'The upload could not be stored. Try again.' }, 502);
    }

    // The row is committed, so real usage counts it now and the claim is spent.
    await env.DB.prepare('DELETE FROM upload_reservations WHERE id = ?').bind(reservationId).run();

    return json(
      {
        upload: { id, bytes: body.byteLength, type, url: `/api/uploads/${id}` },
        usage: {
          workspace: await uploadUsage(env, workspace.id, cutoff),
          account: await accountUploadUsage(env, account, cutoff),
        },
        limit: quota,
      },
      201,
    );
  }

  // Current usage plus the list, so a client can show how much room is left and
  // offer the delete that the quota error tells the user to do.
  if (path === '/api/uploads' && method === 'GET') {
    await env.DB.prepare(UPLOAD_SCHEMA).run();
    await env.DB.prepare(UPLOAD_SCHEMA_EXTRA).run();
    const account = await accountForWorkspace(env, workspace.id);
    const quota = quotaFor(account);
    const cutoff = Date.now() - RESERVATION_TTL;
    const rows = await env.DB
      .prepare('SELECT id, bytes, type, created_at FROM uploads WHERE workspace_id = ? ORDER BY created_at DESC LIMIT 200')
      .bind(workspace.id)
      .all();
    return json({
      usage: {
        workspace: await uploadUsage(env, workspace.id, cutoff),
        account: await accountUploadUsage(env, account, cutoff),
      },
      limit: quota,
      uploads: (rows.results || []).map((row) => ({
        id: row.id,
        bytes: row.bytes,
        type: row.type,
        createdAt: row.created_at,
      })),
    });
  }

  // Without this the quota message would be advice nobody can follow.
  if (path.startsWith('/api/uploads/') && method === 'DELETE') {
    if (!env.FILES) {
      return json({ error: 'Upload storage is not provisioned for this deployment.' }, 503);
    }

    await env.DB.prepare(UPLOAD_SCHEMA).run();

    const id = path.slice('/api/uploads/'.length);
    const row = await env.DB
      .prepare('SELECT * FROM uploads WHERE id = ? AND workspace_id = ?')
      .bind(id, workspace.id)
      .first();
    if (!row) return json({ error: 'No such upload.' }, 404);

    await env.FILES.delete(row.object_key);
    await env.DB.prepare('DELETE FROM uploads WHERE id = ?').bind(id).run();

    const account = await accountForWorkspace(env, workspace.id);
    const cutoff = Date.now() - RESERVATION_TTL;

    return json({
      deleted: id,
      usage: {
        workspace: await uploadUsage(env, workspace.id, cutoff),
        account: await accountUploadUsage(env, account, cutoff),
      },
      limit: quotaFor(account),
    });
  }

  if (path.startsWith('/api/uploads/') && method === 'GET') {
    if (!env.FILES) {
      return json({ error: 'Upload storage is not provisioned for this deployment.' }, 503);
    }

    await env.DB.prepare(UPLOAD_SCHEMA).run();

    const id = path.slice('/api/uploads/'.length);
    const row = await env.DB
      .prepare('SELECT * FROM uploads WHERE id = ? AND workspace_id = ?')
      .bind(id, workspace.id)
      .first();
    if (!row) return json({ error: 'No such upload.' }, 404);

    const object = await env.FILES.get(row.object_key);
    if (!object) return json({ error: 'The stored object is gone.' }, 404);

    return new Response(object.body, {
      headers: {
        'content-type': row.type,
        // Private: an upload belongs to one workspace.
        'cache-control': 'private, max-age=3600',
        ...CORS,
      },
    });
  }

  // Sends a real delivery and reports what the receiver answered, so "is my
  // endpoint actually receiving this?" is answerable without a log tail.
  if (path === '/api/webhook/test' && method === 'POST') {
    await env.DB.prepare(WEBHOOK_SCHEMA).run();
    const row = await env.DB
      .prepare('SELECT url FROM webhooks WHERE workspace_id = ?')
      .bind(workspace.id)
      .first();
    if (!row || !row.url) return json({ error: 'No webhook configured.' }, 400);

    const payload = {
      event: 'command.finished',
      commandId: 'test_' + randomHex(6),
      action: 'stats',
      status: 'done',
      ok: true,
      output: 'webhook test delivery',
      device: { id: 'test', name: 'webhook test' },
      finishedAt: Date.now(),
    };

    const result = await postWebhook(row.url, payload, 5000);
    return result.error ? json(result, 502) : json(result);
  }

  if (path === '/api/webhook') {
    await env.DB.prepare(WEBHOOK_SCHEMA).run();

    if (method === 'GET') {
      const row = await env.DB
        .prepare('SELECT url FROM webhooks WHERE workspace_id = ?')
        .bind(workspace.id)
        .first();
      return json({ url: row ? row.url : null });
    }

    if (method === 'PUT' || method === 'POST') {
      const body = await readJson(request);
      const url = String(body.url || '').trim();
      let parsed;
      try {
        parsed = new URL(url);
      } catch {
        return json({ error: 'That is not a URL.' }, 400);
      }
      if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
        return json({ error: 'Webhooks must be http or https.' }, 400);
      }
      if (url.length > 500) return json({ error: 'URL too long.' }, 400);
      await env.DB
        .prepare(
          'INSERT INTO webhooks (workspace_id, url, created_at) VALUES (?, ?, ?) ' +
            'ON CONFLICT(workspace_id) DO UPDATE SET url = excluded.url',
        )
        .bind(workspace.id, url, Date.now())
        .run();
      return json({ ok: true, url });
    }

    if (method === 'DELETE') {
      await env.DB.prepare('DELETE FROM webhooks WHERE workspace_id = ?').bind(workspace.id).run();
      return json({ ok: true, url: null });
    }

    return json({ error: 'Method not allowed.' }, 405);
  }

  if (path === '/api/me' && method === 'GET') {
    const devices = await env.DB
      .prepare('SELECT * FROM devices WHERE workspace_id = ? ORDER BY created_at')
      .bind(workspace.id)
      .all();
    const commands = await env.DB
      .prepare('SELECT COUNT(*) AS n FROM commands WHERE workspace_id = ?')
      .bind(workspace.id)
      .first();
    return json({
      workspace: { id: workspace.id, name: workspace.name, createdAt: workspace.created_at },
      devices: (devices.results || []).map(deviceView),
      commandCount: commands ? commands.n : 0,
      version: VERSION,
    });
  }

  if (path === '/api/workspaces' && method === 'DELETE') {
    await env.DB.batch([
      env.DB.prepare('DELETE FROM commands WHERE workspace_id = ?').bind(workspace.id),
      env.DB.prepare('DELETE FROM devices WHERE workspace_id = ?').bind(workspace.id),
      env.DB.prepare('DELETE FROM app_jobs WHERE workspace_id = ?').bind(workspace.id),
      env.DB.prepare('DELETE FROM apps WHERE workspace_id = ?').bind(workspace.id),
      env.DB.prepare('DELETE FROM workspaces WHERE id = ?').bind(workspace.id),
    ]);
    return json({ ok: true });
  }

  if (path === '/api/workspaces/rotate-key' && method === 'POST') {
    const apiKey = `aeth_${randomHex(24)}`;
    await env.DB
      .prepare('UPDATE workspaces SET key_hash = ? WHERE id = ?')
      .bind(await sha256(apiKey), workspace.id)
      .run();
    return json({ apiKey });
  }

  /* ------------------------------------------------ ecosystem: apps */

  if (path === '/api/apps/register' && method === 'POST') {
    const body = await readJson(request);
    const manifest = body.manifest;
    if (!manifest || typeof manifest !== 'object') {
      return json({ error: 'Missing manifest.' }, 400);
    }
    const slug = String(manifest.slug || '').toLowerCase();
    if (!SLUG.test(slug)) {
      return json({ error: 'manifest.slug must be 2-32 chars: a-z, 0-9, hyphen.' }, 400);
    }
    const actions = Array.isArray(manifest.actions) ? manifest.actions : [];
    if (!actions.length || actions.length > 64) {
      return json({ error: 'manifest.actions must list 1-64 actions.' }, 400);
    }
    for (const action of actions) {
      if (!ACTION_ID.test(String(action.id || ''))) {
        return json({ error: `Invalid action id: ${action.id}` }, 400);
      }
    }

    const name = String(manifest.name || slug).slice(0, 60);
    const description = String(manifest.description || '').slice(0, 280);
    const serialised = JSON.stringify(manifest).slice(0, 40000);
    const existing = await env.DB
      .prepare('SELECT * FROM apps WHERE workspace_id = ? AND slug = ?')
      .bind(workspace.id, slug)
      .first();

    const appToken = `aetha_${randomHex(24)}`;
    const tokenHash = await sha256(appToken);

    let id;
    if (existing) {
      id = existing.id;
      await env.DB
        .prepare('UPDATE apps SET name = ?, description = ?, manifest = ?, token_hash = ?, last_seen = ? WHERE id = ?')
        .bind(name, description, serialised, tokenHash, Date.now(), id)
        .run();
    } else {
      id = randomHex(8);
      await env.DB
        .prepare(
          'INSERT INTO apps (id, workspace_id, slug, name, description, manifest, token_hash, last_seen, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)',
        )
        .bind(id, workspace.id, slug, name, description, serialised, tokenHash, Date.now(), Date.now())
        .run();
    }

    return json({ appId: id, appToken, slug, name }, 201);
  }

  if (path === '/api/apps' && method === 'GET') {
    const apps = await env.DB
      .prepare('SELECT * FROM apps WHERE workspace_id = ? ORDER BY created_at')
      .bind(workspace.id)
      .all();
    return json({ apps: (apps.results || []).map(appView) });
  }

  const appMatch = path.match(/^\/api\/apps\/([a-f0-9]{16})$/);
  if (appMatch && method === 'DELETE') {
    await env.DB
      .prepare('DELETE FROM app_jobs WHERE app_id = ? AND workspace_id = ?')
      .bind(appMatch[1], workspace.id)
      .run();
    await env.DB
      .prepare('DELETE FROM apps WHERE id = ? AND workspace_id = ?')
      .bind(appMatch[1], workspace.id)
      .run();
    return json({ ok: true });
  }

  const invokeMatch = path.match(/^\/api\/apps\/([a-f0-9]{16})\/invoke$/);
  if (invokeMatch && method === 'POST') {
    const body = await readJson(request);
    const action = String(body.action || '');
    if (!ACTION_ID.test(action)) return json({ error: 'Invalid action id.' }, 400);

    const app = await env.DB
      .prepare('SELECT * FROM apps WHERE id = ? AND workspace_id = ?')
      .bind(invokeMatch[1], workspace.id)
      .first();
    if (!app) return json({ error: 'Unknown app.' }, 404);

    const manifest = parseManifest(app);
    const declared = (manifest.actions || []).some((a) => a.id === action);
    if (!declared) return json({ error: `${action} is not declared in the manifest.` }, 400);

    const id = randomHex(8);
    await env.DB
      .prepare(
        'INSERT INTO app_jobs (id, workspace_id, app_id, action, input, status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)',
      )
      .bind(id, workspace.id, app.id, action, JSON.stringify(body.input || {}).slice(0, 8000), 'queued', Date.now())
      .run();
    return json({ job: { id, action, status: 'queued' } }, 201);
  }

  if (path === '/api/apps/jobs' && method === 'GET') {
    const appId = url.searchParams.get('app');
    const limit = Math.min(Number(url.searchParams.get('limit') || 30) || 30, 100);
    const statement = appId
      ? env.DB
          .prepare('SELECT * FROM app_jobs WHERE workspace_id = ? AND app_id = ? ORDER BY created_at DESC LIMIT ?')
          .bind(workspace.id, appId, limit)
      : env.DB
          .prepare('SELECT * FROM app_jobs WHERE workspace_id = ? ORDER BY created_at DESC LIMIT ?')
          .bind(workspace.id, limit);
    const rows = await statement.all();
    return json({
      jobs: (rows.results || []).map((row) => ({
        id: row.id,
        appId: row.app_id,
        action: row.action,
        status: row.status,
        output: row.output,
        createdAt: row.created_at,
      })),
    });
  }

  if (path === '/api/devices' && method === 'GET') {
    const devices = await env.DB
      .prepare('SELECT * FROM devices WHERE workspace_id = ? ORDER BY created_at')
      .bind(workspace.id)
      .all();
    return json({ devices: (devices.results || []).map(deviceView) });
  }

  const deviceMatch = path.match(/^\/api\/devices\/([a-f0-9]{16})$/);
  if (deviceMatch && method === 'DELETE') {
    await env.DB
      .prepare('DELETE FROM devices WHERE id = ? AND workspace_id = ?')
      .bind(deviceMatch[1], workspace.id)
      .run();
    return json({ ok: true });
  }

  const commandMatch = path.match(/^\/api\/devices\/([a-f0-9]{16})\/command$/);
  if (commandMatch && method === 'POST') {
    const body = await readJson(request);
    const action = String(body.action || '');
    if (!ACTION_ID.test(action)) return json({ error: 'Invalid action id.' }, 400);

    const device = await env.DB
      .prepare('SELECT * FROM devices WHERE id = ? AND workspace_id = ?')
      .bind(commandMatch[1], workspace.id)
      .first();
    if (!device) return json({ error: 'Unknown device.' }, 404);

    const id = randomHex(8);
    // Flat scalars only, capped: these travel to the agent and are read by a
    // fixed action, never interpolated into a shell string.
    const args = body.args && typeof body.args === 'object'
      ? JSON.stringify(body.args).slice(0, 500)
      : null;
    await env.DB
      .prepare(
        'INSERT INTO commands (id, workspace_id, device_id, action, args, status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)',
      )
      .bind(id, workspace.id, device.id, action, args, 'queued', Date.now())
      .run();

    return json({ command: { id, deviceId: device.id, action, status: 'queued', createdAt: Date.now() } }, 201);
  }

  if (path === '/api/commands' && method === 'GET') {
    const deviceId = url.searchParams.get('device');
    const limit = Math.min(Number(url.searchParams.get('limit') || 40) || 40, 100);
    const statement = deviceId
      ? env.DB
          .prepare('SELECT * FROM commands WHERE workspace_id = ? AND device_id = ? ORDER BY created_at DESC LIMIT ?')
          .bind(workspace.id, deviceId, limit)
      : env.DB
          .prepare('SELECT * FROM commands WHERE workspace_id = ? ORDER BY created_at DESC LIMIT ?')
          .bind(workspace.id, limit);
    const rows = await statement.all();
    return json({ commands: (rows.results || []).map(commandView) });
  }

  /* -------------------------------------------------------------- sync */

  // Conversations and memory, last write wins per document. The client sends
  // its own store format, so the relay never has to understand a conversation.
  if (path === '/api/sync' && method === 'GET') {
    const kind = String(url.searchParams.get('kind') || 'conversation').slice(0, 24);
    const since = Number(url.searchParams.get('since') || 0) || 0;
    const rows = await env.DB
      .prepare(
        'SELECT doc_id, payload, updated_at FROM sync_docs WHERE workspace_id = ? AND kind = ? AND updated_at > ? ORDER BY updated_at DESC LIMIT 200',
      )
      .bind(workspace.id, kind, since)
      .all();
    return json({
      docs: (rows.results || []).map((row) => ({
        id: row.doc_id,
        payload: row.payload,
        updatedAt: row.updated_at,
      })),
    });
  }

  if (path === '/api/sync' && method === 'POST') {
    const body = await readJson(request);
    const kind = String(body.kind || 'conversation').slice(0, 24);
    const docs = Array.isArray(body.docs) ? body.docs.slice(0, 6) : [];
    let count = 0;
    for (const doc of docs) {
      const id = String(doc.id || '').slice(0, 64);
      const payload = typeof doc.payload === 'string' ? doc.payload : '';
      const updatedAt = Number(doc.updatedAt || 0) || Date.now();
      if (!id || !payload || payload.length > 256 * 1024) continue;
      await env.DB
        .prepare(
          'INSERT INTO sync_docs (workspace_id, kind, doc_id, payload, updated_at) VALUES (?, ?, ?, ?, ?) ' +
            'ON CONFLICT(workspace_id, kind, doc_id) DO UPDATE SET payload = excluded.payload, updated_at = excluded.updated_at ' +
            'WHERE excluded.updated_at >= sync_docs.updated_at',
        )
        .bind(workspace.id, kind, id, payload, updatedAt)
        .run();
      count += 1;
    }
    return json({ ok: true, count });
  }

  return json({ error: 'Not found.' }, 404);
}

export default {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);

    // The hourly seal is opportunistic: it rides on live traffic, so no cron
    // trigger is needed and an idle deployment simply seals on its next request.
    if (ctx && env.FILES && url.pathname.startsWith('/api/')) {
      ctx.waitUntil(
        // ensureSchema first: on a cold isolate the seal would otherwise query a
        // table that the request it rides on has not created yet.
        ensureSchema(env)
          .then(() => auditExportDue(env))
          .then((due) => (due ? exportAudit(env).then(() => pruneAuditLog(env)).then(() => reapSandboxes(env)) : null))
          .catch(() => null),
      );
    }

    if (url.pathname.startsWith('/api/')) {
      try {
        return await api(request, env, url);
      } catch (error) {
        return json({ error: error && error.message ? error.message : 'Server error.' }, 500);
      }
    }
    // Hand assets back untouched. Re-wrapping the ASSETS response to add cache
    // headers kept the original content-encoding on a re-streamed body, and the
    // browser silently refused to execute app.js — a blank panel with no error.
    // Cache-busting is done with a version query in index.html instead.
    return env.ASSETS.fetch(request);
  },
};
