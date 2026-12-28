const NM="/CHEMIN/VERS/LE/PROJET/Tech/test-bot/node_modules",mf=require(NM+'/mineflayer'),V=require(NM+'/vec3').Vec3,fs=require('fs');
const say=l=>fs.appendFileSync(__dirname+'/lobby-run/in',l+'\n'),sleep=m=>new Promise(r=>setTimeout(r,m)),ck=(n,o,d='')=>console.log(o?'PASS':'FAIL','-',n,d);
const join=n=>{const b=mf.createBot({host:'127.0.0.1',port:+(process.env.PP||25598),username:n,version:'26.1',auth:'offline'});b.on('kicked',r=>console.log('kicked',n,JSON.stringify(r).slice(0,300)));b.on('error',e=>console.log('err',n,e.message));return new Promise(r=>b.once('spawn',()=>r(b)))};
module.exports={say,sleep,join,ck,V,fs};
