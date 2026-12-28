// four players at a time sprint through the four portals, with every step length phase, some jumping: nobody may be pushed back
const L=require('./lib.js'),{say,sleep,join,ck}=L;setTimeout(()=>{console.log('TIMEOUT');process.exit(1)},75000);const O='execute in minecraft:overworld run ';const R=process.argv[2];
const D=[['x',256,1,90,134.5],['z',98,1,180,292.5],['z',170,-1,0,292.5],['x',328,-1,-90,134.5]],C=['lyon','bordeaux','paris-ouest','rouen'];
(async()=>{let bad=0,through=0,runs=0;await Promise.all(D.map(async([ax,pl,s,yaw,c],i)=>{await sleep(i*200);const n='Da'+R+i,b=await join(n);await sleep(700);if(b.currentWindow)b.closeWindow(b.currentWindow);say('gamemode survival '+n);say(`campus set ${n} ${C[i]}`);
let back=0;b._client.on('position',()=>{back++});await sleep(3000);
for(let k=0;k<6;k++){say(O+`tp ${n} 292.5 157 134.5 180 0`);await sleep(1300);const far=7+k*.045;say(O+`tp ${n} ${ax==='x'?pl+.5+s*far:c} 159 ${ax==='x'?c:pl+.5+s*far} ${yaw} 0`);await sleep(1900);
back=0;b.setControlState('sprint',true);b.setControlState('forward',true);if(k%2)b.setControlState('jump',true);const t=Date.now(),z=()=>(b.entity.position[ax]-pl-.5)*s;while(z()>-1.2&&Date.now()-t<2600)await sleep(10);const end=z();b.clearControlStates();runs++;if(end<=-1.2)through++;if(back){bad++;console.log('  pushed back',back,'at',C[i],'phase',k,'end',end.toFixed(2))}await sleep(300)}}));
ck('sprints through',through===runs&&!bad,`${through} of ${runs}, pushed back in ${bad}`);process.exit(0)})();
