// Checks the shop: vendor placement, menu, buy, sell, sell-all, weekly limit, not enough coins, vendor invulnerable.
// Usage: node shop.js <port> <server folder>   (server in offline mode; its console is <folder>/.run/in)
const mineflayer = require('mineflayer');
const fs = require('fs');
const path = require('path');

const [port, dir] = [Number(process.argv[2]), process.argv[3]];
const consoleIn = path.join(dir, '.run/in');
const results = [];
const check = (name, ok, detail = '') => { results.push(ok); console.log(ok ? 'PASS' : 'FAIL', '-', name, detail); };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const say = (line) => fs.writeFileSync(consoleIn, line + '\n');
setTimeout(() => { console.log('TIMEOUT'); process.exit(1); }, 180000);

const bot = mineflayer.createBot({ host: '127.0.0.1', port, username: 'Shopper' + Math.floor(Math.random() * 1000), version: '26.1', auth: 'offline' });
const log = [];
bot.on('messagestr', (m) => log.push(m));
const count = (name) => bot.inventory.items().filter((i) => i.name === name).reduce((n, i) => n + i.count, 0);
const saw = (text, from = 0) => log.slice(from).some((m) => m.includes(text));
async function balance() {
  const from = log.length;
  bot.chat('/solde');
  await sleep(1200);
  const m = log.slice(from).find((x) => x.includes('Ton solde'));
  return m ? Number(m.replace(/[^\d]/g, '')) : NaN;
}
async function openStall(stall) {
  if (bot.currentWindow) bot.closeWindow(bot.currentWindow);
  await sleep(300);
  bot.chat(`/shop open ${stall}`);
  for (let i = 0; i < 20 && !bot.currentWindow; i++) await sleep(200);
  await sleep(500);
  return bot.currentWindow;
}
async function click(slot, button, shift) {
  await bot.clickWindow(slot, button, shift ? 1 : 0).catch((e) => console.log('click error', e.message));
  await sleep(1500);
}

bot.once('spawn', async () => {
  await sleep(1500);
  if (bot.currentWindow) bot.closeWindow(bot.currentWindow);
  say(`op ${bot.username}`);
  say(`campus set ${bot.username} lyon`);
  await sleep(1000);
  bot.chat('/play');
  await sleep(4000);
  say(`clear ${bot.username}`);
  say(`campus coins ${bot.username} +5000`);
  await sleep(1500);
  const start = await balance();
  check('starts with coins', start >= 5000, String(start));

  // Vendor.
  bot.chat('/shop vendor construction');
  await sleep(1500);
  const vendor = Object.values(bot.entities).find((e) => e.name === 'villager' && e.position.distanceTo(bot.entity.position) < 3);
  check('vendor spawned', !!vendor);
  if (vendor) {
    await bot.activateEntity(vendor).catch(() => {});
    for (let i = 0; i < 20 && !bot.currentWindow; i++) await sleep(200);
    check('right-click opens the menu', !!bot.currentWindow);
    if (bot.currentWindow) bot.closeWindow(bot.currentWindow);
    await sleep(500);
    bot.attack(vendor);
    await sleep(800);
    bot.attack(vendor);
    await sleep(800);
    check('vendor survives hits', !!bot.entities[vendor.id] && bot.entities[vendor.id].isValid !== false);
  }

  // Buy one lot of cobblestone (slot 0 of Construction).
  await openStall('construction');
  let b0 = await balance();
  await openStall('construction');
  await click(0, 0, false);
  const b1 = await balance();
  check('buy gives 64 cobblestone', count('cobblestone') === 64, String(count('cobblestone')));
  check('buy takes coins', b1 < b0 && b0 - b1 <= 32, `${b0} -> ${b1}`);

  // Sell it back (right click).
  await openStall('construction');
  await click(0, 1, false);
  const b2 = await balance();
  check('right click sells the lot', count('cobblestone') === 0, String(count('cobblestone')));
  check('sale pays less than the price', b2 > b1 && b2 - b1 < b0 - b1, `${b1} -> ${b2}`);

  // Sell all at the Revente stall.
  say(`give ${bot.username} cobblestone 128`);
  say(`give ${bot.username} iron_ingot 32`);
  say(`give ${bot.username} dirt 10`);
  await sleep(1500);
  await openStall('revente');
  await click(49, 0, false);
  const b3 = await balance();
  check('sell all takes resellable items', count('cobblestone') === 0 && count('iron_ingot') === 0, `${count('cobblestone')} cobble, ${count('iron_ingot')} iron`);
  check('sell all keeps the rest', count('dirt') === 10);
  check('sell all pays', b3 > b2, `${b2} -> ${b3}`);

  // Weekly limit: totem is slot 6 of Spécial, 3 per week for the whole server.
  say(`campus coins ${bot.username} +10000`);
  await sleep(1000);
  for (let i = 0; i < 4; i++) {
    await openStall('special');
    await click(6, 0, false);
  }
  check('totems capped at 3 per week', count('totem_of_undying') === 3, String(count('totem_of_undying')));
  check('limit message', saw('Limite atteinte'));

  // Not enough coins.
  say(`campus coins ${bot.username} -1000000`);
  await sleep(1000);
  const from = log.length;
  await openStall('construction');
  await click(0, 0, false);
  check('cannot buy without coins', saw('pas assez', from) && count('cobblestone') === 0);

  console.log(results.every(Boolean) ? 'ALL PASSED' : 'SOME CHECKS FAILED');
  bot.quit();
  setTimeout(() => process.exit(results.every(Boolean) ? 0 : 1), 500);
});
bot.on('kicked', (r) => console.log('kicked:', JSON.stringify(r).slice(0, 200)));
