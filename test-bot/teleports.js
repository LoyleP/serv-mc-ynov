// Checks /sethome, /home, /spawn, /tpa + /tpaccept and /back with two fake players (single-world mode, local only).
// Usage: node teleports.js <port> <server folder>   (server in offline mode; its console is <folder>/.run/in)
const mineflayer = require('mineflayer');
const fs = require('fs');
const path = require('path');

const [port, dir] = [Number(process.argv[2]), process.argv[3]];
const consoleIn = path.join(dir, '.run/in');
const spawns = fs.readFileSync(path.join(dir, 'plugins/YnovCampus/spawns.yml'), 'utf8');
const pad = (id) => {
  const m = spawns.match(new RegExp(`  ${id}:\\n    x: (-?\\d+)\\n    z: (-?\\d+)\\n    y: (-?\\d+)`));
  return { x: +m[1] + 0.5, z: +m[2] + 0.5 };
};
const results = [];
const check = (name, ok, detail = '') => { results.push(ok); console.log(ok ? 'PASS' : 'FAIL', '-', name, detail); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const near = (bot, p, r = 3) => Math.hypot(bot.entity.position.x - p.x, bot.entity.position.z - p.z) < r;
const say = (line) => fs.writeFileSync(consoleIn, line + '\n');
setTimeout(() => { console.log('TIMEOUT'); process.exit(1); }, 150000);

function join(name) {
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: name, version: '26.1', auth: 'offline' });
  bot.log = [];
  bot.on('messagestr', (m) => bot.log.push(m));
  bot.on('windowOpen', (w) => setTimeout(() => bot.closeWindow(w), 300));
  bot.on('kicked', (r) => console.log(name, 'kicked:', JSON.stringify(r).slice(0, 200)));
  return new Promise((res) => bot.once('spawn', () => res(bot)));
}
const saw = (bot, text) => bot.log.some((m) => m.includes(text));
async function waitNear(bot, p, ms = 12000) {
  for (let t = 0; t < ms; t += 500) { if (near(bot, p)) return true; await sleep(500); }
  return false;
}

(async () => {
  const tag = Math.floor(Math.random() * 1000);
  const a = await join('HomeA' + tag);
  const b = await join('HomeB' + tag);
  await sleep(2000);
  const lyon = pad('lyon');
  const paris = pad('paris-ouest');
  say(`campus set ${a.username} lyon`);
  say(`campus set ${b.username} paris-ouest`);
  await sleep(1500);
  a.chat('/play');
  b.chat('/play');
  check('A reaches the Lyon pad', await waitNear(a, lyon));
  check('B reaches the Paris Ouest pad', await waitNear(b, paris));
  await sleep(1500);

  a.chat('/sethome base');
  await sleep(1500);
  check('/sethome saves a home', saw(a, 'base'), a.log.slice(-1)[0]);

  const spawnAt = a.entity.position.clone();
  a.chat('/spawn');
  await sleep(8000);
  check('/spawn leaves after the warm-up', !near(a, lyon, 50), `now ${a.entity.position}`);

  a.chat('/home');
  check('/home brings A back to the home', await waitNear(a, spawnAt));
  await sleep(1500);

  a.chat(`/tpa ${b.username}`);
  await sleep(1500);
  check('B receives the request', saw(b, a.username));
  b.chat('/tpaccept');
  check('/tpaccept moves A to B', await waitNear(a, paris));
  await sleep(1500);

  a.chat('/back');
  check('/back returns A to its last place', await waitNear(a, spawnAt));

  a.chat('/tpdeny');
  await sleep(1000);
  check('/tpdeny with nothing pending answers', saw(a, 'Aucune demande'));

  console.log(results.every(Boolean) ? 'ALL PASSED' : 'SOME CHECKS FAILED');
  a.quit(); b.quit();
  setTimeout(() => process.exit(results.every(Boolean) ? 0 : 1), 500);
})();
