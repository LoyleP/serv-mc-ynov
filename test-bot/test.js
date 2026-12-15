// End-to-end check of the campus flow with a fake player. Run while test mode is ON (see testmode.py).
// Usage: node test.js [campus-id]
const mineflayer = require('mineflayer');
const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
const target = process.argv[2] || 'lyon';

const config = fs.readFileSync(path.join(ROOT, 'survival/plugins/YnovCampus/config.yml'), 'utf8');
const ids = [...config.matchAll(/\{ id: ([a-z-]+),/g)].map((m) => m[1]);
const index = ids.indexOf(target);
if (index < 0) { console.error('Unknown campus', target); process.exit(2); }
const slot = ids.length <= 14 ? (index < 7 ? 10 + index : 19 + (index - 7)) : index;

const spawns = fs.readFileSync(path.join(ROOT, 'survival/plugins/YnovCampus/spawns.yml'), 'utf8');
const zone = spawns.match(new RegExp(`  ${target}:\\n    x: (-?\\d+)\\n    z: (-?\\d+)\\n    y: (-?\\d+)`));
if (!zone) { console.error('No pasted zone for', target); process.exit(2); }
const sp = config.match(/zone-spawn: \{ dx: ([\d.-]+), dy: ([\d.-]+), dz: ([\d.-]+)/);
const expected = { x: +zone[1] + +sp[1], y: +zone[3] + 1, z: +zone[2] + +sp[3] };

// Fresh player every run: forget the bot's saved campus.
require('child_process').execFileSync('python3', ['-I', '-c',
  'import sqlite3,sys;c=sqlite3.connect(sys.argv[1]);c.execute("DELETE FROM campus_players WHERE name=\'YnovBot\'");c.commit()',
  path.join(ROOT, 'shared/campus.db')]);

const results = [];
const check = (name, ok, detail = '') => { results.push(ok); console.log(ok ? 'PASS' : 'FAIL', '-', name, detail); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const waitFor = (emitter, event, ms) => new Promise((resolve) => {
  const timer = setTimeout(() => { emitter.removeListener(event, on); resolve(null); }, ms);
  const on = (...args) => { clearTimeout(timer); resolve(args); };
  emitter.once(event, on);
});

const bot = mineflayer.createBot({ host: 'localhost', port: 25565, username: 'YnovBot', version: '26.1', auth: 'offline' });
bot.on('kicked', (r) => console.log('kicked:', JSON.stringify(r).slice(0, 200)));
bot.on('error', (e) => console.log('error:', e.message));
setTimeout(() => { console.log('TIMEOUT'); process.exit(1); }, 150000);

(async () => {
  const spawned = await waitFor(bot, 'spawn', 30000);
  check('joins the network and spawns in the lobby', !!spawned);
  if (!spawned) return finish();

  const win = await waitFor(bot, 'windowOpen', 15000);
  check('campus menu opens by itself', !!win, win ? `title=${JSON.stringify(win[0].title).slice(0, 60)}` : '');
  if (!win) return finish();
  const items = win[0].slots.filter((s) => s).length;
  check('menu lists all campuses', items >= ids.length, `${items} items, expected ${ids.length}`);

  bot.clickWindow(slot, 0, 0).catch(() => {});
  console.log(`clicked slot ${slot} (${target})`);

  await waitFor(bot, 'respawn', 20000);
  const deadline = Date.now() + 30000;
  let pos = null;
  while (Date.now() < deadline) {
    pos = bot.entity && bot.entity.position;
    if (pos && Math.hypot(pos.x - expected.x, pos.z - expected.z) < 4) break;
    await sleep(500);
  }
  await sleep(3000); // the plugin moves the player twice; read the final position
  pos = bot.entity.position.clone();
  const near = pos && Math.hypot(pos.x - expected.x, pos.z - expected.z) < 4 && Math.abs(pos.y - expected.y) < 6;
  check(`arrives at the ${target} arrival spot`, !!near,
    pos ? `at ${pos.x.toFixed(1)}, ${pos.y.toFixed(1)}, ${pos.z.toFixed(1)}; expected ${expected.x.toFixed(1)}, ${expected.y.toFixed(1)}, ${expected.z.toFixed(1)}` : 'no position');
  if (!near) {
    const bx = Math.floor(expected.x), bz = Math.floor(expected.z), col = [];
    for (let y = Math.floor(expected.y) - 14; y <= Math.floor(expected.y) + 2; y++) col.push(y + ':' + (bot.blockAt(new (require('vec3').Vec3)(bx, y, bz)) || {}).name);
    console.log('column at spot', col.join(' '));
    return finish();
  }

  await sleep(3000);
  const below = bot.blockAt(pos.offset(0, -1, 0).floored());
  if (below) {
    const name = below.name;
    try { await Promise.race([bot.dig(below), sleep(6000)]); } catch (e) { /* refused is fine */ }
    await sleep(2000);
    const after = bot.blockAt(below.position);
    check('block under the player cannot be broken', after && after.name === name, `${name} -> ${after && after.name}`);
  } else {
    check('block under the player is loaded', false);
  }
  finish();
})();

function finish() {
  console.log(results.every(Boolean) && results.length >= 5 ? 'ALL PASSED' : 'SOME CHECKS FAILED');
  bot.quit();
  setTimeout(() => process.exit(results.every(Boolean) ? 0 : 1), 500);
}
