import {readFileSync,writeFileSync,copyFileSync} from 'node:fs';
import {parse,compileStyle} from '../../frontend/node_modules/@vue/compiler-sfc/dist/compiler-sfc.cjs.js';
const out='design/color-preview-2026-11-10/';
copyFileSync('frontend/node_modules/vue/dist/vue.global.prod.js',out+'vue.js');
const names=['components/Portrait','components/BottomNav','components/Dialogue','components/RoundAnalysis','pages/home','pages/casting','pages/simulation'];
const components={};let css=readFileSync('miniprogram/src/App.vue','utf8').match(/<style>([\s\S]*?)<\/style>/)[1];
for(const [i,name] of names.entries()){
const {descriptor:d}=parse(readFileSync('miniprogram/src/'+name+'.vue','utf8'));const id='data-v-preview'+i;
let template=d.template.content.replace(/<(\/?)view\b/g,'<$1div').replace(/<(\/?)text\b/g,'<$1span').replace(/<image\b/g,'<img').replace(/@tap/g,'@click').replaceAll('/static/','../../miniprogram/src/static/');
components[name.split('/').pop()]={template,__scopeId:id};
for(const s of d.styles)css+=compileStyle({source:s.content,filename:name+'.vue',id,scoped:s.scoped}).code;
}
css=css.replace(/(^|\n)page\s*\{/g,'$1body {').replace(/([\d.]+)rpx/g,(_,n)=>(Number(n)*390/750)+'px');
css=css.replace(/(?<![-\w.])image\b/g,'img').replace(/(?<![-\w.])view\b/g,'div').replace(/(?<![-\w.])text(?=[\s.{:#>\[])/g,'span');
const map={'#e8f1f8':'#fffdf6','#102638':'#253f3b','#102b3d':'#2c6254','#0c2233':'#183b32','#10283b':'#183b32','#4e6576':'#59645a','#dce9f2':'#f3edcd','#d7e6f0':'#f3edcd','#122334':'#253f3b','#bf5725':'#2c6254','#ad461f':'#2c6254','#d9662d':'#367560','#e97541':'#d6b752','#235d86':'#2c6254','#ccdce8':'#d5d8c5','#cbdce9':'#d5d8c5','#aebfcd':'#abb9a3','#b9cbd8':'#abb9a3','#cedde8':'#d5d8c5','#294c62':'#435f52','#b5542a':'#2c6254','#ccdde9':'#d5d8c5','#273f52':'#435f52','#456173':'#60796a','#102739':'#203e34','#d6e8f3':'#f3edcd','#526c7e':'#59645a','#ad481f':'#2c6254','#adbdc9':'#abb9a3','#bf6034':'#2c6254','#425f73':'#60796a','#aabdc9':'#b8c2ae','#324553':'#435f52','#df733c':'#2c6254','#d9e7f0':'#f3edcd','#d56831':'#2c6254','#31536a':'#435f52','#c9dbe7':'#d5d8c5','#eef6fb':'#fffdf6','#ff9356':'#efd87c','#ffc396':'#efd87c','#071925e8':'#183b32e8','#bdcdda':'#d5d8c5','#e7f0f8':'#fffdf6','#dce8f3':'#eee8ca','#f4e6db':'#f3edcd','#6d351e':'#64521f','#dbe9f3':'#e4eee7','#214962':'#253f3b','#92adbf':'#abb9a3','#f7e3cf':'#f3edcd','#4c3024':'#64521f','#274458':'#435f52','#ed9054':'#efd87c','#f7b171':'#efd87c','#ffe7d4':'#f3edcd','#cedfe9':'#d5d8c5','#ffd294':'#f3edcd','#ffcc60':'#efd87c','#f87520':'#8eaa6e','#e58b49':'#8eaa6e'};
writeFileSync(out+'original.css',css);writeFileSync(out+'warm.css',css.replace(/#[0-9a-f]{3,8}\b/gi,c=>map[c.toLowerCase()]||c));
writeFileSync(out+'components.js','window.previewComponents='+JSON.stringify(components));
writeFileSync(out+'palette.json',JSON.stringify(map,null,2));
