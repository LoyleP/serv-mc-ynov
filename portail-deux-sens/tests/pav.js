// builds a small pavilion on Lyon's land (private copy) and opens it with the command an operator would use
const L=require('./lib.js'),{say,sleep,join,ck}=L;setTimeout(()=>{console.log('TIMEOUT');process.exit(1)},55000);const O='execute in minecraft:overworld run ';const N='Pavop',X=3988,Z=2998,Y=100;
(async()=>{say('op '+N);const b=await join(N);const said=[];b.on('messagestr',m=>said.push(m));await sleep(800);if(b.currentWindow)b.closeWindow(b.currentWindow);say('gamemode creative '+N);say(O+`tp ${N} ${X}.5 ${Y+3} ${Z}.5 0 0`);await sleep(4000);
for(let y=0;y<40;y+=6)say(O+`fill ${X-35} ${Y+y} ${Z-35} ${X+35} ${Y+y+5} ${Z+35} air`);
say(O+`fill ${X-35} ${Y-1} ${Z-35} ${X+35} ${Y-1} ${Z+35} grass_block`);
say(O+`fill ${X-4} ${Y} ${Z-4} ${X+4} ${Y+12} ${Z+4} stone_bricks hollow`);say(O+`fill ${X-3} ${Y-1} ${Z-3} ${X+3} ${Y-1} ${Z+3} oak_planks`);
say(O+`fill ${X-3} ${Y} ${Z-3} ${X+3} ${Y+10} ${Z+3} air`);
for(const s of[-4,4]){say(O+`fill ${X+s} ${Y} ${Z-2} ${X+s} ${Y+10} ${Z+2} air`);say(O+`fill ${X-2} ${Y} ${Z+s} ${X+2} ${Y+10} ${Z+s} air`)}
for(let i=0;i<24;i++)say(O+`setblock ${X-12+i} ${Y} ${Z-20} ${i%2?'gold_block':'lapis_block'}`);
await sleep(1200);said.length=0;
b.chat('/campus portail retour guide');await sleep(900);const g=Object.values(b.entities).filter(e=>/block_display/.test(e.name)).map(e=>e.position.toString());console.log('guide',g.join(' '));
say(O+`tp ${N} ${X-2}.5 ${Y} ${Z}.5 90 0`);await sleep(500);b.chat('/campus portail retour');await sleep(700);
say(O+`tp ${N} ${X-4}.5 ${Y} ${Z}.5 90 0`);await sleep(500);b.chat('/campus portail retour');await sleep(900);b.chat('/campus portail retour guide');await sleep(500);
console.log(said.filter(m=>/uverture|etour|uide|cadre|Déc/.test(m)).join('\n'));console.log(L.fs.readFileSync(__dirname+'/lobby-run/plugins/YnovCampus/retours.yml','utf8'));process.exit(0)})();
