// leak.js id kind speed : moves around a portal on the campus; nothing of the hub may be in sight past the frame
// was ghost.js id speed rounds : flies hub -> campus -> hub ... through the west pair, ends 95 blocks out on the campus, and compares everything its game shows with what a game that has just joined there shows
const L=require('./lib.js'),{say,sleep,join,ck,V}=L;const [,,ID,KIND='circle',SP='5.6',SEC='25']=process.argv;setTimeout(()=>{console.log('TIMEOUT');process.exit(1)},75000);const N='Gh'+ID,O='execute in minecraft:overworld run ';
const D=[-768,-84,-304]; // hub -> campus
const snap=s0=>0;
const SOL=new Set();
(async()=>{let b=await join(N);await sleep(700);if(b.currentWindow)b.closeWindow(b.currentWindow);const reg=b.registry;for(const q of reg.blocksArray)if(q.boundingBox==='block'&&!q.transparent&&!/leaves|glass|slab|stairs|wall|fence|trapdoor|door|carpet|snow|lantern|chain|portal|path|farmland|pot|candle|head|banner|bars|azalea|root|moss_carpet|rail|button|plate|sign|bed|chest|anvil|bell/.test(q.name))for(let i=q.minStateId;i<=q.maxStateId;i++)SOL.add(i);
say('gamemode creative '+N);say(`campus set ${N} bordeaux`);b.creative.startFlying();b.physicsEnabled=false;
// the real map first, from too far away to see through any portal
const real=new Map(),X0=-508,Z0=-170;for(const[x,z]of[[-640,-170],[-376,-170],[-508,-302],[-508,-38]]){say(O+`tp ${N} ${x} 110 ${z} 0 0`);await sleep(5500);for(let X=(x>>4)-8;X<=(x>>4)+8;X++)for(let Z=(z>>4)-8;Z<=(z>>4)+8;Z++){const k=X+','+Z;if(real.has(k))continue;const c=b.world.getColumn(X,Z);if(!c)continue;const a=new Uint16Array(256*170);let i=0;for(let y=30;y<200;y++)for(let zz=0;zz<16;zz++)for(let xx=0;xx<16;xx++)a[i++]=c.getBlockStateId(new V(xx,y,zz));real.set(k,a)}}
const R=(x,y,z)=>{const a=real.get((x>>4)+','+(z>>4));return a&&y>=30&&y<200?a[(y-30)*256+(z&15)*16+(x&15)]:-1};
const ghosts=new Map();const K=(x,y,z)=>x+','+y+','+z;const put=(x,y,z,s)=>{const r=R(x,y,z);if(r<0)return;if(s===r)ghosts.delete(K(x,y,z));else ghosts.set(K(x,y,z),[x,y,z,s,r])};
b._client.on('multi_block_change',q=>{const c=q.chunkCoordinates;for(const r of q.records){const v=Number(r);put(c.x*16+(v>>8&15),c.y*16+(v&15),c.z*16+(v>>4&15),Math.floor(v/4096))}});b._client.on('block_change',q=>put(q.location.x,q.location.y,q.location.z,q.type));
let wholes=0;b._client.on('map_chunk',q=>{wholes++;const kk=q.x+','+q.z,a=real.get(kk);if(!a)return;const c=b.world.getColumn(q.x,q.z);if(!c)return;for(let y0=48;y0<176;y0+=16){const d=c.sections[(y0-c.minY)>>4].data;const one=d.data&&d.data.constructor.name==='SingleValueContainer'||d.constructor.name==='SingleValueContainer';for(let i=0;i<4096;i++){const s=d.get(i),y=y0+(i>>8),r=a[(y-30)*256+(i&255)],X=q.x*16+(i&15),Z=q.z*16+(i>>4&15);if(s===r){if(ghosts.size)ghosts.delete(K(X,y,Z))}else ghosts.set(K(X,y,Z),[X,y,Z,s,r])}}});
const F=3,H0=75-F,H1=86+F; // the building: its four walls, openings of 5 by 11 and a frame of 3 blocks around
const FULL=new Uint8Array(70000);for(const q of reg.blocksArray)for(let i=q.minStateId;i<=q.maxStateId;i++){const h=q.stateShapes?q.stateShapes[i-q.minStateId]:q.shapes;const f=h&&h.length===1&&h[0].join()==='0,0,0,1,1,1';if(f&&!q.transparent&&!/leaves|glass|slab|stairs/.test(q.name))FULL[i]=1}
const now=(x,y,z)=>{const h=ghosts.get(K(x,y,z));return h?h[3]:R(x,y,z)};const DO=[[0,-512],[0,-504],[2,-174],[2,-166]];const where={};
const vis=(e,g)=>{if(g[0]>=-516&&g[0]<=-500&&g[2]>=-178&&g[2]<=-162&&g[1]>=72&&g[1]<=92)return false;let n=0,at=null;for(const[ox,oy,oz]of[[.5,.5,.5],[.1,.9,.1],[.9,.9,.9],[.1,.9,.9],[.9,.9,.1]]){const t=[g[0]+ox,g[1]+oy,g[2]+oz],d=t.map((v,i)=>v-e[i]),L=Math.hypot(...d);let ok=true;let w=null;
 for(const[a,pl]of DO){const q=(pl+.5-e[a])/d[a];if(!(q>0&&q<1))continue;const o=2-a,u=e[o]+d[o]*q-(a===0?-172:-510),y=e[1]+d[1]*q-75;if(u>=0&&u<=5&&y>=0&&y<=11){ok=false;break}if(!w||q<w[0])w=[q,(a?'z':'x')+pl,Math.floor(u),Math.floor(y)]}
 for(let s=0.3;ok&&s<L-0.9;s+=0.2){const x=Math.floor(e[0]+d[0]/L*s),y=Math.floor(e[1]+d[1]/L*s),z=Math.floor(e[2]+d[2]/L*s);if((x!==g[0]||y!==g[1]||z!==g[2])&&FULL[now(x,y,z)])ok=false}
 if(ok){n++;at=w}}if(n>=2){const k=at?at.slice(1).join(' '):'beside';where[k]=(where[k]||0)+1;return true}return false};

// path in real time, 20 places a second, with the way creative flight speeds up and slows down
const sp=+SP/20,LAGS=[0,3,6,9];const path=[];{let a=2.2,w=0,r=17,y=80,dir=1,tw=0;const T=SEC*20+20;let rnd=+ID.charCodeAt(0)*7+3;const R1=()=>(rnd=(rnd*1103515245+12345)%2147483648)/2147483648;let next=0,rt=20,yt=82;
 for(let t=0;t<T;t++){if(KIND==='user'){if(t>=next){const k=R1();dir=k<.4?1:k<.8?-1:0;rt=11+R1()*20;yt=77+R1()*20;next=t+20+R1()*45}}else{dir=1;rt=15;yt=78}
 tw=dir*sp;w+=(tw-w)*0.09;a+=w/r;r+=Math.max(-.5,Math.min(.5,(rt-r)*.05));y+=Math.max(-.37,Math.min(.37,(yt-y)*.08));path.push([-507.5+r*Math.cos(a),y,-169.5+r*Math.sin(a)])}}
if(KIND==='walk'||KIND==='pass'){path.length=0;let a=0;for(let t=0;t<SEC*20+20;t++){if(KIND==='walk'){const r=13+5*Math.sin(t*.02);a+=sp/r;path.push([-507.5+r*Math.cos(a),76,-169.5+r*Math.sin(a)])}else{const w=34,per=4*w/sp,f=(t%per)/per,o=f<.5?-w+4*w*f:3*w-4*w*f;path.push([-507.5-14,78,-169.5+o])}}}
const go=p=>{b.entity.position.set(...p)};{const p=path[0];go(p);say(O+`tp ${N} ${p.join(' ')} 0 0`);await sleep(5500)}
const res=LAGS.map(()=>({bad:0,worst:0,sum:0}));const seen=[];const t0=Date.now();let last=-1,n=0,behind=0,full=0,fulln=0;let turn=0;
await new Promise(done=>{const tick=()=>{const t=Math.floor((Date.now()-t0)/50);if(t>=SEC*20){done();return}if(t!==last){behind+=t-last-1;last=t;const p=path[t];go(p);b.look(Math.atan2(-(-507.5-p[0]),-(-169.5-p[2])),0,true);
 if(t%5===4){n++;const all=[...ghosts.values()].filter(g=>!(g[0]>=-516&&g[0]<=-500&&g[2]>=-178&&g[2]<=-162&&g[1]>=72&&g[1]<=92));full+=all.length;const li=turn++%LAGS.length,L=LAGS[li],e=path[t+L].slice();e[1]+=1.62;const step=Math.max(1,Math.floor(all.length/700));let c=0;for(let i=turn%step;i<all.length;i+=step)if(vis(e,all[i])){c+=step;if(seen.length<4)seen.push(`lag ${L} t${t} `+all[i].slice(0,3).join(' ')+' '+(reg.blocksByStateId[all[i][3]]||{}).name+' eye '+e.map(v=>v.toFixed(0)).join(' '))}const q=res[li];q.n=(q.n||0)+1;q.sum+=c;if(c)q.bad++;q.worst=Math.max(q.worst,c)}}
 setTimeout(tick,4)};tick()});
ck(`${N} ${KIND} ${SP} b/s`,res[0].bad===0,res.map((q,i)=>`drawn ${LAGS[i]*50}ms late: ${q.bad}/${q.n} worst ${q.worst}`).join(' | ')+` || spawn blocks out on average ${Math.round(full/n)}, whole ${wholes}, missed ticks ${behind} ${seen.join(' ; ')}`);process.exit(0)})();
