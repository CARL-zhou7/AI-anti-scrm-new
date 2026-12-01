import {spawn} from 'node:child_process';
import {writeFileSync} from 'node:fs';
import {resolve} from 'node:path';
import assert from 'node:assert/strict';
const root=resolve('design/color-preview-2026-11-10');
const chrome=spawn('C:/Program Files/Google/Chrome/Application/chrome.exe',['--headless=new','--disable-gpu','--no-first-run','--remote-debugging-port=9251','--user-data-dir='+process.env.TEMP+'/zhizha-color-review'],{windowsHide:true,stdio:'ignore'});
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let socket;
try{
for(let i=0;i<50;i++){try{await fetch('http://127.0.0.1:9251/json/version');break}catch{await sleep(200)}}
const tab=await(await fetch('http://127.0.0.1:9251/json/new?about:blank',{method:'PUT'})).json();socket=new WebSocket(tab.webSocketDebuggerUrl);await new Promise(r=>socket.onopen=r);let id=0;const pending=new Map();socket.onmessage=e=>{const data=JSON.parse(e.data);if(data.id){const p=pending.get(data.id);pending.delete(data.id);data.error?p.reject(data.error):p.resolve(data.result)}};
const send=(method,params={})=>new Promise((resolve,reject)=>{pending.set(++id,{resolve,reject});socket.send(JSON.stringify({id,method,params}))});
const evaluate=async expression=>(await send('Runtime.evaluate',{expression,returnByValue:true})).result.value;
await send('Page.enable');
const checks=[];
for(const key of ['home','casting','people','dialogue','analysis','orb']){
await send('Emulation.setDeviceMetricsOverride',{width:390,height:844,deviceScaleFactor:1,mobile:false});
await send('Page.navigate',{url:'file:///'+root.replaceAll('\\','/')+'/phone.html?screen='+key});await sleep(400);
const errors=await evaluate('document.querySelector("#app").innerText');assert.ok(errors.length>20,key+' rendered');
assert.equal(await evaluate('[...document.images].every(i=>i.complete&&i.naturalWidth>0)'),true,key+' images');
const boxes=await evaluate('JSON.stringify([...document.querySelectorAll("#app *")].map(e=>{const r=e.getBoundingClientRect();return [r.x,r.y,r.width,r.height]}))');
writeFileSync(root+'/'+key+'-new.png',Buffer.from((await send('Page.captureScreenshot',{format:'png'})).data,'base64'));
await evaluate('document.querySelector("#theme").href="original.css"');await sleep(100);
assert.equal(await evaluate('JSON.stringify([...document.querySelectorAll("#app *")].map(e=>{const r=e.getBoundingClientRect();return [r.x,r.y,r.width,r.height]}))'),boxes,key+' unchanged geometry');
writeFileSync(root+'/'+key+'-old.png',Buffer.from((await send('Page.captureScreenshot',{format:'png'})).data,'base64'));
checks.push(key+' rendered, images loaded, original/new geometry identical');
if(key==='analysis'){await evaluate('replayScore()');await sleep(100);assert.equal(await evaluate('document.querySelector(".score-pulse").textContent'),'+6');checks.push('original score-pulse animation and +6 verified')}
}
writeFileSync(root+'/verification.json',JSON.stringify(checks,null,2));console.log(checks);
}finally{socket?.close();chrome.kill()}
