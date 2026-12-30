// Checks Ycoins: welcome bonus, /solde, /pay (ok, too much, self), and the admin /campus coins, with two fake players.
// Usage: node coins.js <port> <server folder>   (server in offline mode; its console is <folder>/.run/in)
const mineflayer = require('mineflayer');
const fs = require('fs');
const path = require('path');

const [port, dir] = [Number(process.argv[2]), process.argv[3]];
const consoleIn = path.join(dir, '.run/in');
const results = [];
const check = (name, ok, detail = '') => { results.push(ok); console.log(ok ? 'PASS' : 'FAIL', '-', name, detail); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const say = (line) => fs.writeFileSync(consoleIn, line + '\n');
setTimeout(() => { console.log('TIMEOUT'); process.exit(1); }, 120000);

function join(name) {
  const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: name, version: '26.1', auth: 'offline' });
  bot.log = [];
  bot.on('messagestr', (m) => bot.log.push(m));
  bot.on('windowOpen', (w) => setTimeout(() => bot.closeWindow(w), 300));
  return new Promise((res) => bot.once('spawn', () => res(bot)));
}
const last = (bot, text) => [...bot.log].reverse().find((m) => m.includes(text)) || '';
async function balance(bot) {
  bot.log.length = 0;
  bot.chat('/solde');
  await sleep(1500);
  const m = last(bot, 'Ton solde');
  return m ? Number(m.replace(/[^\d]/g, '')) : NaN;
}

(async () => {
  const tag = Math.floor(Math.random() * 1000);
  const a = await join('CoinA' + tag);
  const b = await join('CoinB' + tag);
  await sleep(2000);
  check('no coins before a campus', (await balance(a)) === 0);
  say(`campus set ${a.username} lyon`);
  say(`campus set ${b.username} lille`);
  await sleep(1500);
  // campus set from the console does not pay the bonus: a reconnect does (players who already had a campus).
  a.quit(); b.quit();
  await sleep(1500);
  const a2 = await join(a.username);
  const b2 = await join(b.username);
  await sleep(2500);
  check('welcome bonus on join with a campus', a2.log.some((m) => m.includes('pour démarrer')));
  check('balance is 100', (await balance(a2)) === 100);

  a2.chat(`/pay ${b2.username} 30`);
  await sleep(2000);
  check('/pay confirms to the payer', a2.log.some((m) => m.includes('Tu as envoyé')));
  check('/pay tells the receiver', b2.log.some((m) => m.includes(`${a2.username} t'a envoyé`)));
  check('payer has 70', (await balance(a2)) === 70);
  check('receiver has 130', (await balance(b2)) === 130);

  await sleep(1200);
  a2.chat(`/pay ${b2.username} 500`);
  await sleep(1500);
  check('cannot pay more than the balance', a2.log.some((m) => m.includes("pas assez")));
  check('balance unchanged after refusal', (await balance(a2)) === 70);

  await sleep(1200);
  a2.chat(`/pay ${a2.username} 5`);
  await sleep(1000);
  check('cannot pay yourself', a2.log.some((m) => m.includes('toi-même')));

  await sleep(1200);
  a2.chat(`/pay ${b2.username} 2.5`);
  await sleep(1000);
  check('decimals refused', a2.log.some((m) => m.includes('Usage')));

  say(`campus coins ${a2.username} +500`);
  await sleep(1500);
  check('admin give', (await balance(a2)) === 570);
  say(`campus coins ${a2.username} -10000`);
  await sleep(1500);
  check('admin take stops at zero', (await balance(a2)) === 0);

  a2.quit(); b2.quit();
  await sleep(1000);
  const a3 = await join(a.username);
  await sleep(2500);
  check('welcome bonus only once', !a3.log.some((m) => m.includes('pour démarrer')) && (await balance(a3)) === 0);

  console.log(results.every(Boolean) ? 'ALL PASSED' : 'SOME CHECKS FAILED');
  a3.quit();
  setTimeout(() => process.exit(results.every(Boolean) ? 0 : 1), 500);
})();
