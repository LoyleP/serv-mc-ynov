// Checks the single-world mode (one server, lobby area + red campus pads) with a fake player.
// Usage: node single.js <port> <server folder> [campus-id]   (server in offline mode, local only)
const mineflayer = require('mineflayer');
const { Vec3 } = require('vec3');
const fs = require('fs');
const path = require('path');

const [port, dir, target = 'lyon'] = [Number(process.argv[2]), process.argv[3], process.argv[4]];
const config = fs.readFileSync(path.join(dir, 'plugins/YnovCampus/config.yml'), 'utf8');
const ids = [...config.matchAll(/\{ id: ([a-z-]+),/g)].map((m) => m[1]);
const index = ids.indexOf(target);
const slot = index < 7 ? 10 + index : 19 + (index - 7);
const spawns = fs.readFileSync(path.join(dir, 'plugins/YnovCampus/spawns.yml'), 'utf8');
const zone = spawns.match(new RegExp(`  ${target}:\\n    x: (-?\\d+)\\n    z: (-?\\d+)\\n    y: (-?\\d+)`));
const pad = { x: +zone[1], y: +zone[3], z: +zone[2] };

const results = [];
const check = (name, ok, detail = '') => { results.push(ok); console.log(ok ? 'PASS' : 'FAIL', '-', name, detail); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const waitFor = (e, ev, ms) => new Promise((res) => {
  const t = setTimeout(() => { e.removeListener(ev, on); res(null); }, ms);
  const on = (...a) => { clearTimeout(t); res(a); };
  e.once(ev, on);
});

const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: 'YnovBot' + Math.floor(Math.random() * 1000), version: '26.1', auth: 'offline' });
bot.on('kicked', (r) => console.log('kicked:', JSON.stringify(r).slice(0, 200)));
bot.on('error', (e) => console.log('error:', e.message));
setTimeout(() => { console.log('TIMEOUT'); process.exit(1); }, 120000);

(async () => {
  check('joins and spawns', !!(await waitFor(bot, 'spawn', 30000)));
  const win = await waitFor(bot, 'windowOpen', 15000);
  check('campus menu opens by itself', !!win);
  if (!win) return finish();
  await sleep(500);
  const compass = bot.inventory.items().some((i) => i.name === 'compass');
  check('new player gets the menu compass', compass);
  const start = bot.entity.position.clone();
  await sleep(1500);
  const w = bot.currentWindow;
  console.log('window', w && w.type, 'slot item', w && w.slots[slot] && w.slots[slot].name);
  if (process.env.VIA_CONSOLE) {
    // The 26.1 bot gets an empty menu through ViaBackwards, so its click is not a real choice. Choose like an admin
    // would (console /campus set), then /play: the same teleport path as the menu.
    fs.writeFileSync(process.env.VIA_CONSOLE, `campus set ${bot.username} ${target}\n`);
    await sleep(2000);
    bot.closeWindow(bot.currentWindow);
    bot.chat('/play');
  } else {
    bot.clickWindow(slot, 0, 0).catch((e) => console.log('click error', e.message));
  }
  let pos = null;
  for (let i = 0; i < 40; i++) {
    await sleep(500);
    pos = bot.entity.position;
    if (Math.hypot(pos.x - pad.x - 0.5, pos.z - pad.z - 0.5) < 2) break;
  }
  await sleep(3000);
  pos = bot.entity.position.clone();
  check(`arrives on the ${target} pad`, Math.hypot(pos.x - pad.x - 0.5, pos.z - pad.z - 0.5) < 2,
    `from ${start.toString()} to ${pos.toString()}, pad ${pad.x} ${pad.y} ${pad.z}`);
  const below = bot.blockAt(pos.offset(0, -1, 0).floored());
  check('stands on red concrete', below && below.name === 'red_concrete', below && below.name);
  if (!process.env.VIA_CONSOLE) check('compass taken back after choosing', !bot.inventory.items().some((i) => i.name === 'compass'));
  if (below) {
    try { await Promise.race([bot.dig(below), sleep(6000)]); } catch (e) { /* refused is fine */ }
    await sleep(1500);
    const after = bot.blockAt(below.position);
    check('pad cannot be broken', after && after.name === 'red_concrete', after && after.name);
  }
  finish();
})();

function finish() {
  console.log(results.every(Boolean) ? 'ALL PASSED' : 'SOME CHECKS FAILED');
  bot.quit();
  setTimeout(() => process.exit(results.every(Boolean) ? 0 : 1), 500);
}
