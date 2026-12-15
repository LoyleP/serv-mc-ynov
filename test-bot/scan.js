// Debug helper: joins as the bot (saved campus) and prints the island's height map. Usage: node scan.js <cx> <cz>
const mineflayer = require('mineflayer');
const { Vec3 } = require('vec3');
const [cx, cz] = process.argv.slice(2).map(Number);
const bot = mineflayer.createBot({ host: 'localhost', port: 25565, username: 'YnovBot', version: '26.1', auth: 'offline' });
setTimeout(() => process.exit(1), 90000);
bot.once('windowOpen', (w) => bot.clickWindow(Number(process.argv[4] || 10), 0, 0).catch(() => {}));
bot.once('spawn', async () => {
  await new Promise((r) => setTimeout(r, 18000));
  const tops = [];
  for (let dz = -26; dz <= 26; dz += 4) {
    let row = '';
    for (let dx = -26; dx <= 26; dx += 4) {
      let h = null, n = '';
      for (let y = 110; y >= 55; y--) { const b = bot.blockAt(new Vec3(cx + dx, y, cz + dz)); if (b && b.name !== 'air' && b.name !== 'cave_air') { h = y; n = b.name; break; } }
      row += String(h === null ? '--' : h).padStart(4);
      if (h !== null) tops.push([h, n, cx + dx, cz + dz]);
    }
    console.log(row);
  }
  tops.sort((a, b) => b[0] - a[0]);
  console.log('highest', tops.slice(0, 5).map((t) => t.join(' ')).join(' | '));
  console.log('pos', bot.entity.position.toString());
  bot.quit(); setTimeout(() => process.exit(0), 500);
});
bot.on('error', (e) => console.log('error', e.message));
