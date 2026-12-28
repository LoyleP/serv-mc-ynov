// nothing of the other side past the frame: stands, walks and strafes in front of an opening; each time every block the game shows where the frame does not cover it must be the real one
const L=require('./lib.js'),{say,sleep,join,ck,V}=L;setTimeout(()=>{console.log('TIMEOUT');process.exit(1)},70000);const O='execute in minecraft:overworld run ',R=process.argv[2],WHO=process.argv[3]||'hub';
const D=WHO==='hub'?[['x',256,1,132,159,1,134.5],['z',98,1,290,159,1,292.5]]:[['x',3984,-1,2996,102,2,2998.5],['z',3002,1,3986,102,2,3988.5]];
(async()=>{let i=0;await Promise.all(D.map(async([ax,pl,s,u0,Y,T,c],i)=>{const n='Pa'+R+i,m='Re'+R+i;const a=await join(n);await sleep(300);const b=await join(m);await sleep(600);for(const q of[a,b])if(q.currentWindow)q.closeWindow(q.currentWindow);for(const q of[n,m])say('gamemode creative '+q);say(`campus set ${n} lyon`);a.physicsEnabled=b.physicsEnabled=false;
// the reference sees the real blocks: it stands behind the wall's height, far above
const at=(e,u,h=0)=>ax==='x'?new V(pl+.5+s*e,Y+h,u):new V(u,Y+h,pl+.5+s*e);let p=at(20,c);
if(WHO==='hub')say(`campus set ${m} none`);const real=new Map();
await sleep(1500);
// real blocks around the frame, read from the server's own map file: nothing is changed there
const tp=async(e,u)=>{p=at(e,u);say(O+`tp ${n} ${p.x} ${p.y} ${p.z} ${ax==='x'?s*90:s>0?180:0} 0`);await sleep(300)};await tp(20,c);await sleep(5000);
const cells=(eye)=>{ // cells whose sight from the eye passes beside the frame
const bad=[];const cen=u0+2.5,H=Y+11+T;for(let k=0;k<(WHO==='hub'?900:260);k++){const side=k%3;let u,y;if(side<2){u=cen+(side?1:-1)*(2.5+T+.03+((k*7)%60)/60*3);y=Y+.2+((k*13)%100)/100*11}else{u=cen+(((k*17)%100)/100-.5)*9;y=H+.03+((k*7)%60)/60*3}
// both faces of the frame have to be missed
const g=ax==='x'?new V(pl+.5-s*.5,y,u):new V(u,y,pl+.5-s*.5),gn=at(.5,0),v=g.minus(eye);const f=x=>eye.plus(v.scaled(x)),un=ax==='x'?eye.z+(u-eye.z)*((eye.x-(pl+.5+s*.5))/(eye.x-(pl+.5-s*.5))):eye.x+(u-eye.x)*((eye.z-(pl+.5+s*.5))/(eye.z-(pl+.5-s*.5)));
if(side<2&&Math.abs(un-cen)<2.5+T+.02)continue;let blocked=false;for(let t=.02;t<1;t+=.01){const q=a.blockAt(f(t));if(q&&q.boundingBox==='block'){blocked=true;break}}if(blocked)continue;
for(let t=1.0005;t<1+40/v.norm();t+=(WHO==='hub'?.05:.12)/v.norm()){const w=f(t),q=a.blockAt(w);if(!q)break;bad.push([w.floored(),q.name]);if(q.boundingBox==='block')break}}return bad};
const snaps=[];const snap=(l)=>{const eye=a.entity.position.offset(0,1.62,0),m=new Map();for(const[w,name]of cells(eye))m.set(w.toString(),name);snaps.push([l,m])};
for(const[e,u]of[[3,c],[6,c+2],[12,c-5],[25,c+8],[34,c-3]]){if(WHO!=='hub'||e<34){await tp(e,u);await sleep(1800);snap(`still at ${e}`)}}
const go=async(e1,u1,v,l)=>{const p0=a.entity.position.clone(),q=at(e1,u1),k=Math.ceil(p0.distanceTo(q)/v*20);for(let i=1;i<=k;i++){a.entity.position.set(p0.x+(q.x-p0.x)*i/k,p.y,p0.z+(q.z-p0.z)*i/k);await sleep(50);if(i%4===0&&i>6)snap(l)}};
await tp(8,c-6);await sleep(1500);await go(8,c+6,5.6,'sprint sideways at 8');await tp(18,c-9);await sleep(1500);await go(18,c+9,5.6,'sprint sideways at 18');await tp(22,c+4);await sleep(1500);await go(3,c,5.6,'sprint towards');
fsw(n,ax,pl,snaps)}));
function fsw(n,ax,pl,snaps){L.fs.writeFileSync(__dirname+`/past_${WHO}_${ax}${pl}.json`,JSON.stringify(snaps.map(([l,m])=>[l,[...m]])))}
await sleep(300);process.exit(0)})();
