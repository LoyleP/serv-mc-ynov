// what is seen from the campus through each opening must be the real hub, block for block; nothing of it beside the frame
const L=require('./lib.js'),{say,sleep,join,ck,V}=L;setTimeout(()=>{console.log('TIMEOUT');process.exit(1)},60000);const O='execute in minecraft:overworld run ',R=process.argv[2];
const D=[['x',3984,-1,256,2996,132],['x',3992,1,328,2996,132],['z',2994,-1,98,3986,290],['z',3002,1,170,3986,290]],Y=102,HY=159;
(async()=>{const h=await join('Hub'+R),a=await join('Cam'+R);await sleep(700);for(const b of[h,a])if(b.currentWindow)b.closeWindow(b.currentWindow);
for(const n of['Hub'+R,'Cam'+R])say('gamemode creative '+n);say(`campus set Cam${R} lyon`);h.physicsEnabled=a.physicsEnabled=false;say(O+`tp Hub${R} 292.0 162 134.0`);await sleep(5000);
for(const[ax,pl,s,hp,u0,hu]of D){for(const[off,side]of[[5,0],[14,4],[40,-9]]){const at=ax==='x'?new V(pl+.5+s*off,Y+1,2998.5+side):new V(3988.5+side,Y+1,pl+.5+s*off);say(O+`tp Cam${R} ${at.x} ${at.y} ${at.z} 0 0`);await sleep(400);
const c=ax==='x'?new V(pl+.5,Y+3,2998.5):new V(3988.5,Y+3,pl+.5);a.lookAt(c,true);await sleep(2600);const eye=at.offset(0,1.62,0);let ok=0,bad=0,out=0,unk=0,ex='',leak=0;
const mv=ax==='x'?new V(hp-pl,HY-Y,hu-u0):new V(hu-u0,HY-Y,hp-pl);
for(let i=0;i<20;i++)for(let j=0;j<20;j++){const u=u0+.05+4.9*i/19,y=Y+.05+10.9*j/19,g=ax==='x'?new V(pl+.5-s*.5,y,u):new V(u,y,pl+.5-s*.5),v=g.minus(eye).normalize();let r='';{let hit=0;for(let t=0;t>-1.2/Math.abs(ax==='x'?v.x:v.z);t-=.05){const q=a.blockAt(g.plus(v.scaled(t)));if(q&&q.boundingBox==='block')hit=1}if(hit)continue}
for(let t=.02;t<70;t+=.09){const p=g.plus(v.scaled(t)),q=a.blockAt(p),w=h.blockAt(p.plus(mv));if(!q||!w){r='unk';break}if(w.name==='nether_portal'||q.name==='nether_portal'){r='far portal';break}if(q.name!==w.name){r='bad';ex=ex||`${q.name} for ${w.name} at ${p.plus(mv).floored()} t ${t.toFixed(1)}`;break}if(w.boundingBox==='block'){r='ok';break}}
if(r==='ok'||r==='')ok++;else if(r==='bad')bad++;else unk++}
// beside the frame: the real campus (air and grass here)
for(let i=0;i<60;i++){const u=u0+2.5+(i%2?1:-1)*(5.6+i*.12),y=Y+.4+(i%10),g=ax==='x'?new V(pl+.5,y,u):new V(u,y,pl+.5),v=g.minus(eye).normalize();for(let t=0;t<30;t+=.2){const q=a.blockAt(g.plus(v.scaled(t)));if(q&&q.boundingBox==='block'&&!/leaves|_wood|_log|obsidian|black_concrete|stairs|slab|mossy|podzol|moss|mushroom|fence|shrub|bush|trapdoor|planks|lantern|chain|litter|grass|roots|button|shroomlight|coarse|stone_bricks|grass_block|dirt|oak_planks|gold|lapis/.test(q.name)){leak++;ex=ex||q.name+' '+q.position;break}}}
ck(`${ax}${pl} from ${off} blocks`,bad===0&&ok>120&&leak===0,`right ${ok} wrong ${bad} skipped ${unk} leaking ${leak} ${ex}`)}}process.exit(0)})();
