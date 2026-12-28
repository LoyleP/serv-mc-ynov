// Lyon's flat test ground: the old test pavilion goes, the autumn portal takes its place
const L=require('./lib.js'),{say,sleep,join}=L;setTimeout(()=>{console.log('TIMEOUT');process.exit(1)},55000);const N='Flop',O='execute in minecraft:overworld run ',X=3988,Z=2998,Y=100;
(async()=>{say('op '+N);const b=await join(N);const said=[];b.on('messagestr',m=>said.push(m));await sleep(800);if(b.currentWindow)b.closeWindow(b.currentWindow);say('gamemode creative '+N);say(O+`tp ${N} ${X}.5 ${Y} ${Z+8}.5 180 0`);await sleep(4000);
if(process.argv[2]==='new'){b.chat('/campus portail retour retirer');await sleep(400)}else{b.chat('/campus portail retour annuler');await sleep(2500)}
if(process.argv[2]==='new'){say(O+`fill ${X-13} ${Y} ${Z-22} ${X+13} ${Y+14} ${Z+6} air`);say(O+`fill ${X-12} ${Y-1} ${Z-12} ${X+12} ${Y-1} ${Z+12} grass_block`)}
await sleep(800);say(O+`tp ${N} ${X}.5 ${Y} ${Z}.5 180 0`);await sleep(700);b.chat('/campus portail retour construire');await sleep(2500);console.log(said.filter(m=>/ortail|lace|campus/.test(m)).join('\n'));process.exit(0)})();
