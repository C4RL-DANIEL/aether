// The relay serves host-agent/agent.js at /agent.js so the installer can fetch it
// on a machine that has never seen this repository. A stale copy would hand out an
// old agent, so the two files have to stay byte-identical.
//   node web/test/agent-asset.mjs
import { readFileSync } from 'node:fs';

const out = [];
const check = (label, ok, detail = '') => {
  out.push(ok);
  console.log((ok ? 'PASS ' : 'FAIL ') + label + (detail ? '  ' + detail : ''));
};

const source = readFileSync(new URL('../../host-agent/agent.js', import.meta.url));
let served = null;
try {
  served = readFileSync(new URL('../public/agent.js', import.meta.url));
} catch {
  // reported below
}

check('the relay has an agent.js to serve', Boolean(served));
check(
  'it is the agent from host-agent/',
  Boolean(served) && served.equals(source),
  served ? `${served.length} vs ${source.length} bytes` : 'missing',
);

const failed = out.filter((ok) => !ok).length;
console.log(`\n${out.length - failed}/${out.length} agent asset checks passed`);
process.exit(failed ? 1 : 0);
