import {spawn} from 'node:child_process';
import {writeFileSync} from 'node:fs';
import {resolve} from 'node:path';
import assert from 'node:assert/strict';
const root=resolve('design/exploration-2026-11-10');
const chrome=spawn('C:/Program Files/Google/Chrome/Application/chrome.exe',['--headless=new','--disable-gpu','--no-first-run','--remote-debugging-port=9248','--user-data-dir='+process.env.TEMP+'/zhizha-design-review'],{windowsHide:true,stdio:'ignore'});
const sleep=ms=>new Promise(r=>setTimeout(r,ms));let socket;
try{
for(let i=0;i<50;i++){try{await fetch('http://127.0.0.1:9248/json/version');break}catch{await sleep(200)}}
const tab=await(await fetch('http://127.0.0.1:9248/json/new?about:blank',{method:'PUT'})).json();socket=new WebSocket(tab.webSocketDebuggerUrl);await new Promise(r=>socket.onopen=r);let id=0;const pending=new Map();socket.onmessage=e=>{const data=JSON.parse(e.data);if(data.id){const p=pending.get(data.id);pending.delete(data.id);data.error?p.reject(data.error):p.resolve(data.result)}};
const send=(method,params={})=>new Promise((resolve,reject)=>{pending.set(++id,{resolve,reject});socket.send(JSON.stringify({id,method,params}))});
const evaluate=async expression=>(await send('Runtime.evaluate',{expression,returnByValue:true})).result.value;
await send('Page.enable');
const checks=[];
for(const key of ['a','b','c','d']){
await send('Emulation.setDeviceMetricsOverride',{width:1320,height:1100,deviceScaleFactor:1,mobile:false});await send('Page.navigate',{url:'file:///'+root.replaceAll('\\','/')+'/'+key+'.html'});await sleep(600);
assert.equal(await evaluate('document.querySelectorAll(".phone").length'),3);
assert.equal(await evaluate('[...document.images].every(i=>i.complete&&i.naturalWidth>0)'),true);
writeFileSync(root+'/'+key+'-overview.png',Buffer.from((await send('Page.captureScreenshot',{format:'png'})).data,'base64'));
for(const page of ['home','live','edit']){
await send('Emulation.setDeviceMetricsOverride',{width:390,height:844,deviceScaleFactor:1,mobile:false});await send('Page.navigate',{url:'file:///'+root.replaceAll('\\','/')+'/'+key+'-'+page+'.html'});await sleep(150);writeFileSync(root+'/'+key+'-'+page+'.png',Buffer.from((await send('Page.captureScreenshot',{format:'png'})).data,'base64'));
assert.equal(await evaluate('document.documentElement.scrollWidth<=390'),true);
}
await evaluate('document.querySelector("[data-action=edit]").click();document.querySelector("textarea").value="";document.querySelector("[data-action=save]").click()');assert.match(await evaluate('document.querySelector(".notice").textContent'),/2000/);
await evaluate('document.querySelector("textarea").value="请先核实，再决定。";document.querySelector("[data-action=save]").click()');assert.match(await evaluate('document.querySelector(".notice").textContent'),/等待/);
await evaluate('document.querySelector("[data-action=continue]").click()');assert.match(await evaluate('document.querySelector(".status").textContent'),/自主回应/);
for(const size of [[375,812],[844,390]]){await send('Emulation.setDeviceMetricsOverride',{width:size[0],height:size[1],deviceScaleFactor:1,mobile:false});assert.equal(await evaluate('document.documentElement.scrollWidth<=innerWidth'),true)}
checks.push(key+' images, 3 screens, 390/375/landscape overflow, validation, save, adopt passed');
}
writeFileSync(root+'/verification.json',JSON.stringify(checks,null,2));console.log(checks);
}finally{socket?.close();chrome.kill()}
