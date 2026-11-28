#!/usr/bin/env bash
#
# Aether — self-host installer.
#
#   AETHER_URL=<relay> AETHER_WORKSPACE_KEY=aeth_… bash -c "$(curl -fsSL <relay>/install.sh)"
#
# With AETHER_WORKSPACE_KEY set there is no login at all: the key the panel or the
# approval page handed you is used as-is. Without it, a device code is printed.
#
# Works from anywhere: when there is no host-agent/ nearby, the agent is fetched
# from the relay (AETHER_URL/agent.js) into ~/.aether/host-agent.
#
# Sets up the host agent on THIS machine (laptop, VPS, Raspberry Pi, a phone in
# Termux) and pairs it with your account. The agent dials out, so there is no
# port forwarding and no public IP.
#
#   --new     create a fresh workspace in the account instead of reusing one
#   --help    this text
#
# Your account key is used once, to read the account and mint a workspace key.
# It is never written to disk.

set -euo pipefail

AETHER_URL="${AETHER_URL:-}"
CONFIG_DIR="${HOME}/.aether"
AGENT_DIR="${AETHER_AGENT_DIR:-}"
NEW=0

usage() {
  cat <<'TEXT'
Aether — self-host installer.

  curl -fsSL <relay>/install.sh | bash -s -- --url <relay-url> [--new]

  # already have a workspace key (panel, approval page): no login prompt
  AETHER_URL=<relay-url> AETHER_WORKSPACE_KEY=aeth_… bash -c "$(curl -fsSL <relay-url>/install.sh)"

Sets up the host agent on THIS machine (laptop, VPS, Raspberry Pi, a phone in
Termux) and pairs it with your account. The agent dials out, so there is no port
forwarding and no public IP.

  --url <url>   relay to pair with (or set AETHER_URL)
  --new         create a fresh workspace instead of reusing one
  -h, --help    this text

Run it from this repository, or anywhere else: with no host-agent/ beside you the
agent is downloaded from the relay. AETHER_WORKSPACE_KEY skips the login.
TEXT
}

while [ $# -gt 0 ]; do
  case "$1" in
    --new) NEW=1; shift ;;
    --url)
      AETHER_URL="${2:-}"
      [ -n "${AETHER_URL}" ] || { printf '  error: --url needs a value\n' >&2; exit 2; }
      shift 2
      ;;
    -h | --help) usage; exit 0 ;;
    *) printf 'unknown option: %s (try --help)\n' "$1" >&2; exit 2 ;;
  esac
done

# No baked-in host: a preview deployment is not where anyone should end up by
# default. The relay has to be named.
if [ -z "${AETHER_URL}" ]; then
  printf '  error: no relay URL given.\n\n' >&2
  usage >&2
  exit 2
fi
AETHER_URL="${AETHER_URL%/}"

say() { printf '  %s\n' "$*"; }
die() { printf '  error: %s\n' "$*" >&2; exit 1; }
interactive() { [ -t 0 ]; }

say "Aether installer"
say "relay: ${AETHER_URL}"

# --- node -------------------------------------------------------------------

command -v node >/dev/null 2>&1 ||
  die "node is not installed. Termux: pkg install nodejs-lts. Debian/Ubuntu: apt install nodejs npm"

NODE_MAJOR="$(node -p 'process.versions.node.split(".")[0]')"
[ "${NODE_MAJOR}" -ge 18 ] || die "node 18+ required, found $(node -v)"

# --- account ----------------------------------------------------------------

KEY="${AETHER_ACCOUNT_KEY:-}"
WS_KEY="${AETHER_WORKSPACE_KEY:-}"
WS_NAME=""

# --- device login -----------------------------------------------------------
#
# The default path: ask the relay for a device code, show the human a URL, and
# wait for them to approve it in the browser. Nothing secret is typed into the
# terminal and no account key is written to disk.
if [ -z "${KEY}" ] && [ -z "${WS_KEY}" ]; then
  say "requesting a login code…"
  DEVICE="$(curl -fsS -X POST "${AETHER_URL}/api/device/code" -H 'content-type: application/json' -d '{}')" ||
    die "could not reach the relay at ${AETHER_URL}"

  DEVICE_CODE="$(node -e 'console.log(JSON.parse(process.argv[1]).code)' "${DEVICE}")"
  USER_CODE="$(node -e 'console.log(JSON.parse(process.argv[1]).userCode)' "${DEVICE}")"
  VERIFY_URL="$(node -e 'console.log(JSON.parse(process.argv[1]).verifyUrl)' "${DEVICE}")"
  INTERVAL="$(node -e 'console.log(JSON.parse(process.argv[1]).interval || 2)' "${DEVICE}")"

  printf '\n'
  say "open this URL and approve the code below:"
  say "  ${VERIFY_URL}"
  say "  code: ${USER_CODE}"
  printf '\n'

  for opener in xdg-open open termux-open; do
    if command -v "${opener}" >/dev/null 2>&1; then
      "${opener}" "${VERIFY_URL}" >/dev/null 2>&1 || true
      break
    fi
  done

  say "waiting for approval…"
  WAITED=0
  while [ "${WAITED}" -lt 900 ]; do
    sleep "${INTERVAL}"
    WAITED=$((WAITED + INTERVAL))
    POLL="$(curl -sS -X POST "${AETHER_URL}/api/device/token" \
      -H 'content-type: application/json' \
      -d "{\"code\":\"${DEVICE_CODE}\"}" || true)"

    [ -n "${POLL}" ] || continue
    case "${POLL}" in
      *'"status":"approved"'*)
        WS_KEY="$(node -e 'console.log(JSON.parse(process.argv[1]).workspaceKey)' "${POLL}")"
        WS_NAME="$(node -e 'console.log(JSON.parse(process.argv[1]).workspace.name)' "${POLL}")"
        break
        ;;
      *'"error"'*)
        die "$(node -e 'console.log(JSON.parse(process.argv[1]).error)' "${POLL}")"
        ;;
    esac
  done

  [ -n "${WS_KEY}" ] || die "timed out waiting for approval. Run the installer again."
  say "approved — workspace: ${WS_NAME}"
fi

# Fall back to the account-key path when the device login did not run.
if [ -z "${WS_KEY}" ] && [ -z "${KEY}" ]; then
  interactive || die "no account key. Set AETHER_ACCOUNT_KEY=aetha_… (nothing to prompt with here)"
  printf '  Account key (aetha_…): '
  read -r KEY
fi

# --- account-key path: inspect the account and resolve a workspace -----------

if [ -z "${WS_KEY}" ]; then
  say "checking the account…"
  ME="$(curl -fsS -H "x-aether-account: ${KEY}" "${AETHER_URL}/api/accounts/me")" ||
    die "could not reach the relay, or the account key is wrong"

  node -e '
const me = JSON.parse(process.argv[1]);
console.log(`  account:      ${me.account.name} (${me.account.tier})`);
console.log(`  subscription: ${me.plan.subscription}`);
console.log(`  workspaces:   ${me.workspaces.length} of ${me.plan.workspaces}`);
for (const w of me.workspaces) console.log(`    - ${w.name}  ${w.devices} machine(s), ${w.apps} app(s)`);
' "${ME}"

  WS_COUNT="$(node -e 'console.log(JSON.parse(process.argv[1]).workspaces.length)' "${ME}")"
  WS_NAME="$(node -e 'const m=JSON.parse(process.argv[1]);console.log(m.workspaces[0]?m.workspaces[0].name:"")' "${ME}")"

  if [ "${NEW}" -eq 0 ] && [ "${WS_COUNT}" -eq 0 ]; then
    say "the account has no workspaces yet — creating one"
    NEW=1
  elif [ "${NEW}" -eq 0 ] && interactive; then
    printf '  Workspace key for %s (aeth_…, blank = create a new workspace): ' "${WS_NAME}"
    read -r WS_KEY || true
    [ -n "${WS_KEY}" ] || NEW=1
  elif [ "${NEW}" -eq 0 ]; then
    # No terminal to ask, and the account already has somewhere to run. Creating a
    # second workspace behind the user's back is not a decision this script gets
    # to make.
    die "nothing to prompt with, and this account already has ${WS_COUNT} workspace(s).
          Re-run with --new to create another, or set AETHER_WORKSPACE_KEY=aeth_… to reuse one."
  fi

  if [ "${NEW}" -eq 1 ]; then
    say "creating a workspace inside the account…"
    CREATED="$(curl -sS -X POST "${AETHER_URL}/api/accounts/workspaces" \
      -H 'content-type: application/json' \
      -H "x-aether-account: ${KEY}" \
      -d '{"name":"Self-hosted"}')"

    if printf '%s' "${CREATED}" | grep -q '"error"'; then
      die "$(node -e 'console.log(JSON.parse(process.argv[1]).error)' "${CREATED}")"
    fi

    WS_KEY="$(node -e 'console.log(JSON.parse(process.argv[1]).apiKey)' "${CREATED}")"
    WS_NAME="$(node -e 'console.log(JSON.parse(process.argv[1]).workspace.name)' "${CREATED}")"
    say "workspace created: ${WS_NAME}"
  fi
fi

[ -n "${WS_KEY}" ] || die "no workspace key resolved"

# --- agent ------------------------------------------------------------------

if [ -z "${AGENT_DIR}" ]; then
  for candidate in "$(pwd)/host-agent" "$(pwd)/../host-agent" "${HOME}/aether/host-agent"; do
    if [ -f "${candidate}/agent.js" ]; then AGENT_DIR="${candidate}"; break; fi
  done
fi

# No checkout here: take the agent the relay serves, so the one-liner works on a
# machine that has never seen this repository. It is the same file, not a copy
# anyone has to remember to update.
if [ -z "${AGENT_DIR}" ]; then
  AGENT_DIR="${CONFIG_DIR}/host-agent"
  mkdir -p "${AGENT_DIR}"
  say "fetching the host agent…"
  curl -fsS "${AETHER_URL}/agent.js" -o "${AGENT_DIR}/agent.js" ||
    die "could not download the host agent from ${AETHER_URL}/agent.js"
  [ -s "${AGENT_DIR}/agent.js" ] || die "the downloaded agent is empty"
  node --check "${AGENT_DIR}/agent.js" >/dev/null 2>&1 ||
    die "the downloaded agent is not JavaScript — is ${AETHER_URL} a relay?"
fi

mkdir -p "${CONFIG_DIR}"
umask 077
cat > "${CONFIG_DIR}/config.json" <<JSON
{
  "relay": "${AETHER_URL}",
  "workspace": "${WS_NAME}",
  "workspaceKey": "${WS_KEY}",
  "installedAt": "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
}
JSON
chmod 600 "${CONFIG_DIR}/config.json"
say "config written to ${CONFIG_DIR}/config.json (mode 600)"

say "starting the agent — this machine now appears in your panel"
cd "${AGENT_DIR}"
exec env AETHER_CLOUD_URL="${AETHER_URL}" AETHER_CLOUD_KEY="${WS_KEY}" node agent.js
