'use strict';
const $=id=>document.getElementById(id);
const rate=16700, maxFrames=46760;
const names={clear:'清透铃声',morning:'清晨微光',drop:'水滴',gentle:'温柔和弦'};
const icons={headphones:'<path d="M3 14v-3a9 9 0 0 1 18 0v3M3 12h3v8H4a1 1 0 0 1-1-1zm18 0h-3v8h2a1 1 0 0 0 1-1z"/>',wave:'<path d="M3 10v4m4-7v10m5-14v18m5-14v10m4-7v4"/>',grid:'<path d="M3 3h7v7H3zm11 0h7v7h-7zM3 14h7v7H3zm11 0h7v7h-7z"/>',settings:'<circle cx="12" cy="12" r="3"/><path d="M12 2v3m0 14v3M2 12h3m14 0h3M5 5l2 2m10 10 2 2m0-14-2 2M7 17l-2 2"/>',volume:'<path d="M4 9h4l5-4v14l-5-4H4zM17 9a4 4 0 0 1 0 6m2-8a7 7 0 0 1 0 10"/>',search:'<circle cx="10.5" cy="10.5" r="5.5"/><path d="m15 15 4 4"/>',box:'<path d="M4 11h16v4a4 4 0 0 1-4 4H8a4 4 0 0 1-4-4zm0-3a5 5 0 0 1 5-4h6a5 5 0 0 1 5 4m-8 6v2"/>',star:'<path d="m12 3 2.7 5.5 6.1.9-4.4 4.3 1 6.1-5.4-2.9-5.4 2.9 1-6.1-4.4-4.3 6.1-.9z"/>'};
function svg(key){return '<svg aria-hidden="true" viewBox="0 0 24 24">'+icons[key]+'</svg>';}
function button(text,fn){const b=document.createElement('button');b.textContent=text;b.onclick=fn;return b;}
function text(tag,value){const e=document.createElement(tag);e.textContent=value;return e;}
let toastTimer;
function notice(msg){$('toast').textContent=msg;$('toast').hidden=false;clearTimeout(toastTimer);toastTimer=setTimeout(()=>$('toast').hidden=true,2700);}
let tab='edit', audio, source, trackName='', preset='', seq=0, playSeq=0, playing, playButton, peaks=[];
let start=0, length=0, gain=0, toneBusy=false, activeLibraryId=null, toneDoneTimer;
let toneOperation, flashAt, favoriteOnly=false, caseVolume=null, volumeBusy=false, tonePercent=0, lastToneWrite=null;
const ctx=()=>audio||(audio=new AudioContext());
const fmt=v=>v.toFixed(2)+' s';
for(const [id,title,icon] of [['edit','编辑','wave'],['library','音效库','grid'],['device','设备','headphones'],['profile','设置','settings']]){
 const b=button('',()=>navigate(id));b.dataset.page=id;b.innerHTML=svg(icon);b.append(text('span',title));document.querySelector('nav').append(b);
}
document.querySelectorAll('[data-icon]').forEach(e=>e.innerHTML=svg(e.dataset.icon));
function navigate(id){
 stopSound();
 tab=id;
 window.Phone?.tab?.(id);
 document.querySelectorAll('main').forEach(page=>page.hidden=page.id!==id);
 document.querySelectorAll('nav button').forEach(button=>button.setAttribute('aria-current',button.dataset.page===id?'page':'false'));
 if(id==='library')renderLibrary();
 if(id==='profile' && $('diagnosticDetails').open)refreshDiagnosticLog();
 if(id==='device'&&window.Phone)Phone.devices(false);
 $(id).querySelector('.pageContent').scrollTop=0;
 if(id==='edit')requestAnimationFrame(draw);
}
const darkQuery=matchMedia('(prefers-color-scheme: dark)');
function theme(mode){localStorage.setItem('appearance',mode);const dark=mode==='dark'||mode==='system'&&darkQuery.matches;document.documentElement.classList.toggle('dark',dark);document.querySelectorAll('[data-theme]').forEach(b=>b.classList.toggle('sel',b.dataset.theme===mode));window.Phone?.theme(dark);draw();}
document.querySelectorAll('[data-theme]').forEach(b=>b.onclick=()=>theme(b.dataset.theme));darkQuery.onchange=()=>theme(localStorage.getItem('appearance')||'system');
function stopSound(){++playSeq;if(playing){playing.onended=null;try{playing.stop();}catch{}playing.disconnect();playing=null;}if(playButton){playButton.textContent=playButton.dataset.rest;playButton=null;}}
async function listen(btn,getBuffer){const same=btn===playButton;stopSound();if(same)return;const token=playSeq;try{await ctx().resume();const buf=await getBuffer();if(token!==playSeq)return;playing=ctx().createBufferSource();playing.buffer=buf;playing.connect(ctx().destination);playing.onended=()=>{if(token===playSeq)stopSound();};btn.dataset.rest=btn.textContent;btn.textContent='■　停止';playButton=btn;playing.start();}catch{if(token===playSeq)notice('暂时无法播放这段音频');}}
function draw(){const canvas=$('wave');if(!canvas||!canvas.clientWidth)return;const w=canvas.clientWidth,h=canvas.clientHeight,dpr=Math.min(devicePixelRatio,3);canvas.width=Math.round(w*dpr);canvas.height=Math.round(h*dpr);const c=canvas.getContext('2d');c.scale(dpr,dpr);if(!source)return;const left=w*start/source.duration,right=w*(start+length)/source.duration;const style=getComputedStyle(document.documentElement);c.fillStyle=style.getPropertyValue('--studio-selection');c.fillRect(left,0,right-left,h);const neutral=style.getPropertyValue('--studio-quiet'),active=style.getPropertyValue('--studio-bar');for(let x=0;x<w;x+=2){const i=Math.floor(x/w*peaks.length);const amp=Math.max(.7,(peaks[i]||0)*h*.46);c.fillStyle=x>=left&&x<=right?active:neutral;c.globalAlpha=x>=left&&x<=right?.9:.38;c.fillRect(x,h/2-amp,1.6,2*amp);}c.globalAlpha=1;c.fillStyle=active;c.fillRect(left,0,2,h);c.fillRect(Math.min(w-2,right),0,2,h);}
function sync(){if(!source)return;const dur=source.duration;length=Math.min(dur,2.8,Math.max(Math.min(.01,dur),length));start=Math.max(0,Math.min(start,dur-length));$('start').max=String(Math.max(0,dur-length));$('start').value=start;$('len').max=Math.min(2.8,dur);$('len').value=length;$('gain').value=gain;$('startValue').value=fmt(start);$('lenValue').value=fmt(length);$('gainValue').value=gain.toFixed(1)+' dB';$('interval').textContent=fmt(length)+' / '+fmt(dur);$('total').textContent=fmt(dur);$('size').textContent=(frames()*2).toLocaleString()+' 字节';draw();}
function frames(){return Math.max(1,Math.min(maxFrames,Math.round(length*rate)));}
$('wave').onpointerdown=e=>{if(!source)return;$('wave').setPointerCapture(e.pointerId);moveStart(e);};$('wave').onpointermove=e=>{if($('wave').hasPointerCapture(e.pointerId))moveStart(e);};function moveStart(e){stopSound();start=(e.clientX-$('wave').getBoundingClientRect().left)/$('wave').clientWidth*source.duration;sync();}
for(const id of ['start','len','gain','fade','norm'])$(id).oninput=()=>{stopSound();if(id==='start')start=+$(id).value;if(id==='len')length=+$(id).value;if(id==='gain')gain=+$(id).value;sync();};
async function loadClip(title,key,read,origin=key?'内置音效':'本地音频'){const ticket=++seq;decoding=true;syncDeviceControls();stopSound();$('meta').textContent='正在解码…';try{const buf=await ctx().decodeAudioData(await read());if(ticket!==seq)return;source=buf;trackName=title;preset=key;start=0;length=Math.min(buf.duration,2.8);gain=0;peaks=new Float32Array(512);const channels=Array.from({length:buf.numberOfChannels},(_,i)=>buf.getChannelData(i));for(let bin=0;bin<512;bin++){let peak=0;const lo=Math.floor(bin*buf.length/512),hi=Math.ceil((bin+1)*buf.length/512);for(let i=lo;i<hi;i+=Math.max(1,Math.floor((hi-lo)/256)))for(const ch of channels)peak=Math.max(peak,Math.abs(ch[i]));peaks[bin]=peak;}const max=Math.max(.001,...peaks);peaks=peaks.map(x=>x/max);$('track').textContent=title;$('meta').textContent=origin+' · '+fmt(buf.duration)+' · '+(buf.numberOfChannels===1?'单声道':buf.numberOfChannels+' 声道');document.querySelectorAll('#presets button').forEach(b=>b.classList.toggle('sel',b.dataset.key===key));sync();return true;}catch{if(ticket===seq){$('meta').textContent=source?'仍选用前一段音频':'请选择本地音频';notice('读取失败，请尝试 MP3、WAV 或较短的音频');}}finally{if(ticket===seq){decoding=false;syncDeviceControls();}}}
function loadTone(key){return loadClip(names[key],key,async()=>{const r=await fetch('tone_'+key+'.wav');if(!r.ok)throw Error();return r.arrayBuffer();});}
for(const key of Object.keys(names)){const b=button(names[key],()=>{updateImport(0,'',false);loadTone(key);});b.dataset.key=key;$('presets').append(b);}
$('pick').onclick=()=>$('file').click();
$('file').onchange=e=>{
 const file=e.target.files[0];
 e.target.value='';
 if(!file)return;
 updateImport(0,'',false);
 if(file.size>32*1024*1024){notice('请选择小于 32 MB 的音频');return;}
 loadClip(file.name,'',()=>file.arrayBuffer());
};
let importing=false, decoding=false, preparing=false, saving=false;
function updateImport(percent,message,busy){
 importing=busy;
 syncDeviceControls();
 $('importProgress').hidden=!message;
 $('importBar').value=Math.max(0,percent);
 if(percent<0)$('importBar').removeAttribute('value');
 $('importStatus').textContent=message;
 $('pick').disabled=busy;
 document.querySelectorAll('#presets button').forEach(b=>b.disabled=busy);
 const cancel=$('cancelImport');
 cancel.hidden=!busy||percent>=96;
 cancel.disabled=false;
}
$('cancelImport').onclick=()=>{
 $('cancelImport').disabled=true;
 $('importStatus').textContent='正在取消…';
 window.Phone?.cancelVideoImport();
};
async function loadImportedAudio(title,name){
 updateImport(96,'正在载入 MP3…',true);
 try{
  const loaded=await loadClip(title,'',async()=>{
   const response=await fetch(name);
   if(!response.ok)throw Error();
   return response.arrayBuffer();
  },'视频音轨 · MP3');
  updateImport(loaded?100:0,loaded?'已载入 MP3，可以试听和裁剪':'MP3 载入失败，请重新选择视频',false);
 }finally{
  window.Phone?.releaseVideoAudio(name);
 }
}
window.updateImport=updateImport;
window.loadImportedAudio=loadImportedAudio;
async function renderPCM(){if(!source)throw Error();const n=frames(),factor=10**(gain/20),normalize=$('norm').checked,fade=$('fade').checked;const offline=new OfflineAudioContext(1,n,rate);const node=offline.createBufferSource();node.buffer=source;node.connect(offline.destination);node.start(0,start);const s=(await offline.startRendering()).getChannelData(0);let peak=0;for(const v of s)peak=Math.max(peak,Math.abs(v));const scale=factor*(normalize&&peak>0?.9/peak:1),ramp=Math.min(Math.round(rate*.012),Math.floor(n/2));const bytes=new Uint8Array(n*2),v=new DataView(bytes.buffer);for(let i=0;i<n;i++){const amp=fade&&ramp?Math.min(1,i/ramp,(n-1-i)/ramp):1;const x=Math.max(-1,Math.min(1,s[i]*scale*amp));v.setInt16(i*2,Math.round(x*(x<0?32768:32767)),true);}return bytes;}
function asBuffer(bytes){const b=ctx().createBuffer(1,bytes.length/2,rate);const v=new DataView(bytes.buffer,bytes.byteOffset,bytes.byteLength),samples=b.getChannelData(0);for(let i=0;i<samples.length;i++)samples[i]=v.getInt16(i*2,true)/32768;return b;}
function to64(bytes){let str='';for(let i=0;i<bytes.length;i+=8192)str+=String.fromCharCode(...bytes.subarray(i,i+8192));return btoa(str);}
function syncDeviceControls(){
 const pending=toneBusy||volumeBusy||preparing||!!deviceState.pairing;
 const unavailable=importing||decoding||!source;
 for(const id of ['original','processed','export'])$(id).disabled=unavailable;
 $('save').disabled=unavailable||saving;
 $('writeTone').disabled=pending||unavailable;
 $('restoreTone').disabled=pending;
 $('readCaseVolume').disabled=pending;
 $('scan').disabled=pending;
 $('caseVolume').disabled=pending||caseVolume===null;
 $('applyCaseVolume').disabled=$('caseVolume').disabled||+$('caseVolume').value===caseVolume;
 document.querySelectorAll('.libraryWrite').forEach(button=>button.disabled=pending);
}
function clearToneProgress(){
 $('toneProgressPanel').hidden=true;
 $('restoreStatus').hidden=true;
 const libraryProgress=$('libProgress-'+activeLibraryId);
 if(libraryProgress)libraryProgress.hidden=true;
 activeLibraryId=null;
}
function updateTone(percent,message,busy){
 clearTimeout(toneDoneTimer);
 toneBusy=!!busy;
 if(toneBusy){
  const shown=Math.max(tonePercent,Math.max(0,Math.min(100,percent||0)));
  tonePercent=shown;
  percent=shown;
 }else{
  tonePercent=Math.max(0,Math.min(100,percent||0));
 }
 if(toneOperation==='restore'){
  $('restoreStatus').hidden=false;
  $('restoreStatus').textContent=message;
 }else{
  $('toneBar').style.width=Math.max(0,Math.min(100,percent||0))+'%';
  $('toneStatus').textContent=message;
  $('toneProgressPanel').hidden=activeLibraryId!==null;
  updateLibraryProgress(percent,message,busy);
  if(toneBusy&&percent===100&&flashAt===undefined)flashAt=performance.now();
  $('toneActions').hidden=!(!toneBusy&&percent<100&&toneOperation==='write'&&activeLibraryId===null);
 }
 syncDeviceControls();
 if(!busy&&percent<100&&message){
  notice(message);
  if(toneOperation!=='restore'&&activeLibraryId===null)$('toneProgressPanel').scrollIntoView({block:'nearest'});
 }
 if(!busy&&percent>=100){
  if(flashAt!==undefined)notice(message);
  const remaining=flashAt===undefined?3000:Math.max(0,3000-(performance.now()-flashAt));
  toneDoneTimer=setTimeout(clearToneProgress,remaining);
 }
}
function beginToneOperation(operation,libraryId=null){
 clearTimeout(toneDoneTimer);
 clearToneProgress();
 toneOperation=operation;
 activeLibraryId=libraryId;
 flashAt=undefined;
 tonePercent=0;
 $('toneActions').hidden=true;
 stopSound();
 updateTone(0,operation==='restore'?'准备恢复默认盒音':'正在准备写入',true);
}
function writeEncoded(data,libraryId=null){
 if(!window.Phone){notice('请在 Android 应用中使用盒音写入');return;}
 if(toneBusy||volumeBusy||preparing||deviceState.pairing)return;
 lastToneWrite={data,libraryId};
 beginToneOperation('write',libraryId);
 try{Phone.writeTone(data);}catch{updateTone(0,'无法开始写入，请重试',false);}
}
$('writeTone').onclick=async()=>{
 if($('writeTone').disabled)return;
 const ticket=seq,target=deviceState.selected;
 preparing=true;
 syncDeviceControls();
 try{
  const data=to64(await renderPCM());
  if(ticket!==seq||target!==deviceState.selected||importing||tab!=='edit'){
   notice('素材、目标或页面已切换，已取消写入');
   return;
  }
  preparing=false;
  writeEncoded(data);
 }catch{notice('无法生成盒音数据，请检查选段');}
 finally{preparing=false;syncDeviceControls();}
};
$('restoreTone').onclick=()=>{
 if(!window.Phone||toneBusy||volumeBusy)return;
 beginToneOperation('restore');
 try{Phone.restoreDefault();}catch{updateTone(0,'无法开始恢复，请重试',false);}
};
const from64=s=>Uint8Array.from(atob(s),ch=>ch.charCodeAt(0));
$('original').onclick=()=>listen($('original'),()=>source);$('processed').onclick=()=>listen($('processed'),async()=>asBuffer(await renderPCM()));
const storeKey='boxsound.saved.v1',LIBRARY_LIMIT=5*1024*1024;let libraryCache=null,libraryChars=0;
function entries(){
 if(libraryCache)return libraryCache;
 try{const raw=localStorage.getItem(storeKey)||'[]';libraryChars=raw.length;const parsed=JSON.parse(raw);libraryCache=Array.isArray(parsed)?parsed:[];}catch{libraryCache=[];}
 return libraryCache;
}
function saveEntries(list){const raw=JSON.stringify(list);localStorage.setItem(storeKey,raw);libraryChars=raw.length;libraryCache=list;}
function pcmSize(data){
 const n=data?data.length:0;
 if(!n)return 0;
 let pad=0;
 if(data.charCodeAt(n-1)===61){pad=1;if(n>1&&data.charCodeAt(n-2)===61)pad=2;}
 return Math.max(0,Math.floor(n*3/4)-pad);
}
function sizeLabel(bytes){return bytes>=1024*1024?(bytes/1024/1024).toFixed(1)+' MB':(bytes/1024).toFixed(1)+' KB';}
$('save').onclick=async()=>{
 if($('save').disabled)return;
 saving=true;
 syncDeviceControls();
 try{
  const name=trackName,data=to64(await renderPCM()),list=entries().slice();
  if(list.length>=1000){notice('已达 1000 个音效，请先备份并清理');return;}
  let id=Date.now();
  while(list.some(item=>item.id===id))id++;
  list.unshift({id,name,data,note:''});
  saveEntries(list);
  if(tab==='library')renderLibrary();
  notice('选段已保存到音效库');
 }catch{notice('保存失败，请检查音频或清理音效库空间');}
 finally{saving=false;syncDeviceControls();}
};
function exportFile(name,data){if(window.Phone)Phone.exportRaw(name,data);else notice('请在 Android 应用中导出');}
$('export').onclick=async()=>{try{const name=trackName;exportFile(name,to64(await renderPCM()));}catch{notice('无法生成选段');}};
function updateLibraryProgress(percent,message,busy){if(activeLibraryId===null)return;const el=$('libProgress-'+activeLibraryId);if(!el)return;el.hidden=false;el.querySelector('.progressTrack i').style.width=Math.max(0,Math.min(100,percent||0))+'%';el.querySelector('small').textContent=message||'';el.setAttribute('aria-busy',busy?'true':'false');}
function updateSavedSound(id,changes){
 const list=entries().slice(),index=list.findIndex(entry=>entry.id===id);
 if(index<0)return;
 list[index]=Object.assign({},list[index],changes);
 try{saveEntries(list);renderLibrary();}catch{notice('保存失败，请清理音效库空间后重试');}
}
function noteEditor(item){
 const block=document.createElement('div');
 block.className='noteBlock';
 const note=text('p',(item.note||'').trim()||'暂无备注');note.className='soundNote'+((item.note||'').trim()?'':' emptyNote');
 const edit=button((item.note||'').trim()?'编辑备注':'添加备注',()=>{
  const editor=document.createElement('div');editor.className='noteEditor';
  const input=document.createElement('textarea');input.maxLength=200;input.rows=3;input.placeholder='写下音效的来源、用途或提醒…';input.value=item.note||'';input.setAttribute('aria-label','音效备注');
  const actions=document.createElement('div');actions.className='noteActions';
  const save=button('保存备注',()=>updateSavedSound(item.id,{note:input.value.trim()}));save.className='noteSave';
  actions.append(save,button('取消',()=>renderLibrary()));editor.append(input,actions);block.replaceChildren(editor);input.focus();
 });
 block.append(note,edit);
 return block;
}
function renderLibrary(){
 const list=entries(),box=$('saved'),query=$('librarySearch').value.trim().toLowerCase();
 const results=list.filter(item=>(!favoriteOnly||item.favorite)&&
  (item.name+' '+(item.note||'')).toLowerCase().includes(query));
 box.replaceChildren();
 for(const item of results){
  const card=document.createElement('article');
  const heading=document.createElement('div');heading.className='savedHeading';
  const title=document.createElement('div');
  title.append(text('h3',item.name),text('small',fmt(pcmSize(item.data)/(2*rate))+' · PCM'));
  const favorite=button('',()=>updateSavedSound(item.id,{favorite:!item.favorite}));
  favorite.className='starButton';favorite.innerHTML=svg('star');
  favorite.setAttribute('aria-pressed',String(!!item.favorite));
  favorite.setAttribute('aria-label',item.favorite?'取消收藏':'收藏音效');
  heading.append(title,favorite);
  card.append(heading,noteEditor(item));
  const progress=document.createElement('div');progress.id='libProgress-'+item.id;progress.className='toneProgress libraryProgress';progress.hidden=true;progress.setAttribute('aria-live','polite');
  const track=document.createElement('div');track.className='progressTrack';track.append(document.createElement('i'));
  progress.append(track,text('small',''));card.append(progress);
  const actions=document.createElement('div');actions.className='savedActions';
  const play=button('▷ 试听',()=>listen(play,()=>asBuffer(from64(item.data))));
  const write=button('写入盒音',()=>writeEncoded(item.data,item.id));write.className='libraryWrite accentButton';
  const remove=button('删除',()=>{
   if(!confirm('删除这个已保存的选段？'))return;
   try{saveEntries(entries().filter(x=>x.id!==item.id));renderLibrary();}catch{notice('删除失败，请重试');}
  });
  remove.className='deleteButton';
  actions.append(play,write,button('导出',()=>exportFile(item.name,item.data)),remove);
  card.append(actions);box.append(card);
 }
 if(!results.length){
  const message=!list.length?'截取片段后，点「保存到音效库」。':query?'没有找到匹配的音效。':'还没有收藏的音效。';
  const empty=text('article',message);empty.className='empty';box.append(empty);
 }
 $('count').textContent=list.length+' 个';
 const total=list.reduce((sum,item)=>sum+pcmSize(item.data),0);
 $('storage').textContent=sizeLabel(total);
 const storedBytes=libraryChars*2;
 const near=storedBytes>LIBRARY_LIMIT*.7;
 $('storageHint').hidden=!near;
 if(near)$('storageHint').textContent='音效库编码及备注估计占用 '+sizeLabel(storedBytes)+'，接近浏览器约 5 MB 的存储上限，建议先打包备份，再清理未收藏音效。';
 $('allSounds').setAttribute('aria-pressed',String(!favoriteOnly));
 $('favoritesOnly').setAttribute('aria-pressed',String(favoriteOnly));
 syncDeviceControls();
 if(activeLibraryId!==null){
  updateLibraryProgress(parseInt($('toneBar').style.width)||0,$('toneStatus').textContent,toneBusy);
 }
}
let searchTimer;
$('librarySearch').oninput=()=>{clearTimeout(searchTimer);searchTimer=setTimeout(renderLibrary,120);};
$('allSounds').onclick=()=>{favoriteOnly=false;renderLibrary();};
$('favoritesOnly').onclick=()=>{favoriteOnly=true;renderLibrary();};
$('cleanupUnfavorites').onclick=()=>{
 const list=entries(),keep=list.filter(item=>item.favorite),removed=list.length-keep.length;
 if(!removed){notice('没有可清理的未收藏音效');return;}
 if(!confirm('删除 '+removed+' 个未收藏音效？此操作不可撤销，建议先打包备份。'))return;
 try{saveEntries(keep);favoriteOnly=false;$('librarySearch').value='';renderLibrary();notice('已清理 '+removed+' 个未收藏音效');}
 catch{notice('清理失败，请稍后重试');}
};

let archiveBusy = false;
function setArchiveBusy(busy, message) {
 archiveBusy = busy;
 $('backupAudio').disabled = busy;
 $('shareAudioBackup').disabled = busy;
 $('restoreAudio').disabled = busy;
 $('archiveStatus').textContent = message;
}
function finishArchive(message) {
 setArchiveBusy(false, message);
 notice(message);
}
function validateSavedSounds(list) {
 if (!Array.isArray(list) || list.length > 1000) throw new Error('音效数量无效');
 return list.map(item => {
  if (!item || typeof item.name !== 'string' || !item.name.length || item.name.length > 1024 ||
      (item.note !== undefined && (typeof item.note !== 'string' || item.note.length > 10000)) ||
      (item.favorite !== undefined && typeof item.favorite !== 'boolean') ||
      typeof item.data !== 'string' || item.data.length > 124696 ||
      !/^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$/.test(item.data)) {
   throw new Error('音效信息无效');
  }
  const size = pcmSize(item.data);
  if (!size || size > maxFrames * 2 || size % 2 !== 0) throw new Error('音频长度无效');
  return {name:item.name, data:item.data, note:item.note || '', favorite:item.favorite || false};
 });
}
function packageAudioFor(share) {
 if (archiveBusy) return;
 if (!window.Phone) { notice('请在 Android 应用中保存或分享音频备份'); return; }
 try {
  const list = validateSavedSounds(entries());
  if (!list.length) { finishArchive('音效库为空，请先保存音效'); return; }
  const payload = JSON.stringify(list);
  setArchiveBusy(true, share ? '正在打包全部音效，准备打开分享面板…' : '正在打包全部音效，请选择 ZIP 保存位置…');
  if (share) Phone.shareAudioBackup(payload);
  else Phone.backupAudio(payload);
 } catch { finishArchive('无法打包，请检查音效库数据'); }
}
$('backupAudio').onclick = () => packageAudioFor(false);
$('shareAudioBackup').onclick = () => packageAudioFor(true);
$('restoreAudio').onclick = () => {
 if (archiveBusy) return;
 if (!window.Phone) { notice('请在 Android 应用中恢复音频'); return; }
 setArchiveBusy(true, '请选择盒音工坊生成的音频备份 ZIP…');
 try { Phone.restoreAudio(); }
 catch { finishArchive('无法打开备份，请重试'); }
};
function restoreAudioLibrary(sounds) {
 let added;
 let skipped;
 try {
  const restored = validateSavedSounds(sounds);
  if (!restored.length) throw new Error('备份为空');
  const current = entries();
  const signature = sound => JSON.stringify([sound.name, sound.data, sound.note, sound.favorite]);
  const seen = new Set(validateSavedSounds(current).map(signature));
  const ids = new Set(current.map(sound => sound.id));
  added = [];
  skipped = 0;
  let id = Date.now();
  for (const sound of restored) {
   const key = signature(sound);
   if (seen.has(key)) { skipped++; continue; }
   while (ids.has(id)) id++;
   added.push({id, ...sound});
   ids.add(id++);
   seen.add(key);
  }
  if (current.length + added.length > 1000) throw new Error('合并后音效过多');
  if (added.length) saveEntries([...added, ...current]);
 } catch (error) {
  finishArchive(error.name === 'QuotaExceededError' ? '空间不足，恢复未完成，请清理音效库后重试' : '恢复失败，请检查备份格式、音效数量和现有音效库');
  return;
 }
 stopSound();
 $('librarySearch').value = '';
 favoriteOnly = false;
 renderLibrary();
 finishArchive('已恢复 ' + added.length + ' 个音效，跳过 ' + skipped + ' 个重复音效');
}
window.finishArchive = finishArchive;
window.restoreAudioLibrary = restoreAudioLibrary;
for (const [id, original] of [['projectRepo', false], ['originalRepo', true]]) {
 $(id).onclick = event => {
  if (!window.Phone) return;
  event.preventDefault();
  Phone.openProject(original);
 };
}

let deviceState={paired:[],found:[],selected:'',selectedName:'',pairing:'',scanning:false};
function selectTarget(address){
 if(!window.Phone){notice('请在 Android 应用中切换盒音目标');return;}
 if(toneBusy||volumeBusy||preparing){notice('请等当前操作结束后再切换盒音目标');return;}
 try{Phone.selectDevice(address||'');}catch{notice('暂时无法切换盒音目标，请重试');}
}
function deviceRow(item,known){
 const row=document.createElement('button');row.type='button';row.className='deviceRow';
 const meta=document.createElement('span');meta.className='deviceMeta';
 meta.append(text('b',item.name||'未命名设备'),text('small',(item.address||'')+(item.connected?' · 已连接':'')+(item.rssi===undefined||item.rssi===null?'':' · '+item.rssi+' dBm')));
 if(item.model)meta.append(text('small',item.model+' · 开盒提示音'));
 const tag=text('span',known?(item.supported?'可选':'手动选择'):'配对');
 tag.className='deviceTag';
 row.append(meta,tag);
 return row;
}
function byPreference(list){
 return [...list].sort((a,b)=>((b.supported?1:0)-(a.supported?1:0))||String(a.name).localeCompare(String(b.name),'zh'));
}
function bySignal(list){
 return [...list].sort((a,b)=>((b.rssi??-999)-(a.rssi??-999))||String(a.name).localeCompare(String(b.name),'zh'));
}
function pairTarget(item){
 if(!window.Phone){notice('请在 Android 应用中配对');return;}
 if(toneBusy||volumeBusy){notice('请等当前操作结束后再配对');return;}
 if(!item.address){notice('设备地址无效，请重新扫描');return;}
 notice('已发起配对，请在系统提示中确认');
 try{Phone.pairDevice(item.address);}catch{notice('暂时无法发起配对，请重试');}
}
function updateDevices(info){
 const previousSelected=deviceState.selected;
 deviceState={paired:Array.isArray(info.paired)?info.paired:[],found:Array.isArray(info.found)?info.found:[],selected:info.selected||'',selectedName:info.selectedName||'',pairing:info.pairing||'',scanning:!!info.scanning};
 $('audioState').textContent=info.audio||'蓝牙设备';
 $('scanState').textContent=info.status||'选择盒音目标并查看连接状态';
 $('scan').textContent=deviceState.scanning?'停止扫描':'开始扫描';
 const target=deviceState.paired.find(item=>item.address===deviceState.selected);
 const matches=deviceState.paired.filter(item=>item.supported);
 const single=matches.length===1?matches[0]:null;
 const chosen=target?target.name:deviceState.selected?deviceState.selectedName||'已选设备':
  single?'自动 · '+single.name:matches.length>1?'请选择耳机':'';
 $('targetName').textContent=chosen||'自动选择';
 const active=deviceState.selected?target:single;
 $('targetDetail').textContent=active?[active.address,active.connected?'已连接':'',active.model||'型号未确认'].filter(Boolean).join(' · '):
  deviceState.selected?'不在配对列表中，请重新选择':matches.length>1?'匹配到多副耳机，请在下方选择':'未匹配到机型，可手动选择已改名的耳机';
 $('autoTarget').hidden=!deviceState.selected;
 $('writeTarget').textContent=chosen||'自动选择';
 const host=$('paired');host.replaceChildren();
 const auto=document.createElement('button');auto.type='button';auto.className='deviceRow autoRow'+(deviceState.selected?'':' selected');auto.setAttribute('aria-pressed',String(!deviceState.selected));
 const autoMeta=document.createElement('span');autoMeta.className='deviceMeta';
 autoMeta.append(text('b','自动选择'),text('small','FreeClip 2、FreeBuds 6、Pro 5、7'));
 const autoTag=text('span',deviceState.selected?'改回自动':'当前目标');autoTag.className='deviceTag';
 auto.append(autoMeta,autoTag);
 auto.onclick=()=>{if(deviceState.selected)selectTarget('');};
 host.append(auto);
 const paired=byPreference(deviceState.paired);
 for(const item of paired){
  const row=deviceRow(item,true),on=item.address===deviceState.selected;
  if(on){row.classList.add('selected');row.querySelector('.deviceTag').textContent='当前目标';}
  row.setAttribute('aria-pressed',String(on));
  row.onclick=()=>{if(!on)selectTarget(item.address);};
  host.append(row);
 }
 if(!paired.length){const empty=text('div','尚未读到配对设备，请先在系统蓝牙中配对耳机。');empty.className='deviceEmpty';host.append(empty);}
 const foundHost=$('found');foundHost.replaceChildren();
 for(const item of bySignal(deviceState.found)){
  const known=deviceState.paired.some(entry=>entry.address===item.address);
  const pairing=deviceState.pairing===item.address;
  const row=deviceRow(item,known);
  if(pairing){row.disabled=true;row.querySelector('.deviceTag').textContent='配对中…';}
  else if(item.address===deviceState.selected){row.classList.add('selected');row.querySelector('.deviceTag').textContent='当前目标';}
  row.onclick=()=>{if(pairing)return;if(known)selectTarget(item.address);else pairTarget(item);};
  foundHost.append(row);
 }
 if(!deviceState.found.length)foundHost.textContent=deviceState.scanning?'正在搜索设备…':'暂无附近设备';
 syncDeviceControls();
 if(previousSelected!==deviceState.selected){
  lastToneWrite=null;
  $('toneActions').hidden=true;
 }
 if(previousSelected!==deviceState.selected && !toneBusy && !volumeBusy && caseVolume!==null){
  caseVolume=null;
  $('caseVolume').value=0;
  showVolume(null);
  $('caseVolumeStatus').textContent='已切换盒音目标，请重新读取音量。';
  syncDeviceControls();
 }
}
window.updateDevices=updateDevices;
function refreshDiagnosticLog() {
 const output = $('diagnosticOutput');
 const status = $('diagnosticStatus');
 let report = '';
 let message = '还没有诊断记录。请先在设备页试一次读取音量。';
 try {
  if (typeof window.Phone?.getDiagnosticLog === 'function') {
   report = window.Phone.getDiagnosticLog() || '';
  } else {
   message = '请在安卓应用内查看诊断日志。';
  }
 } catch {
  message = '暂时无法读取诊断日志，请点刷新重试。';
 }
 output.textContent = report;
 output.hidden = !report;
 status.textContent = message;
 status.hidden = !!report;
 $('shareDiagnostics').disabled = !report;
 $('clearDiagnostics').disabled = !report;
 if (report) output.scrollTop = output.scrollHeight;
}
window.refreshDiagnosticLog = refreshDiagnosticLog;
$('diagnosticDetails').addEventListener('toggle', () => {
 if ($('diagnosticDetails').open) refreshDiagnosticLog();
});
$('refreshDiagnostics').onclick = refreshDiagnosticLog;
$('shareDiagnostics').onclick = () => window.Phone?.shareDiagnosticLog();
$('clearDiagnostics').onclick = () => window.Phone?.clearDiagnosticLog();
function filterFaq(){
 const terms=$('faqSearch').value.trim().toLowerCase().split(/\s+/);
 let matches=0;
 for(const row of document.querySelectorAll('#faq details')){
  const content=row.textContent.toLowerCase();
  row.hidden=!terms.every(term=>content.includes(term));
  if(!row.hidden)matches++;
 }
 $('faqEmpty').hidden=matches>0;
}
$('faqSearch').oninput=filterFaq;
$('faqDevice').onclick=()=>navigate('device');
$('faqLog').onclick=showDiagnostics;
$('toneHelp').onclick=()=>{
 navigate('profile');
 $('faqSearch').value='';
 filterFaq();
 $('writeHelp').open=true;
 $('writeHelp').scrollIntoView({block:'start'});
};
function showDiagnostics(){
 navigate('profile');
 $('diagnosticDetails').open = true;
 refreshDiagnosticLog();
 $('diagnostics').scrollIntoView({block:'start'});
}
$('deviceDiagnostics').onclick = showDiagnostics;
$('toneDiagnostics').onclick = showDiagnostics;
$('retryTone').onclick = () => {
 if(!lastToneWrite||toneBusy||volumeBusy)return;
 writeEncoded(lastToneWrite.data,lastToneWrite.libraryId);
};

function showVolume(value){
 $('caseVolumeValue').textContent=value===null?'—':value===0?'静音':value+' / 15';
}
function updateCaseVolume(volume,message,busy){
 volumeBusy=!!busy;
 if(!busy){
  caseVolume=volume;
  $('caseVolume').value=volume??0;
  showVolume(volume);
 }
 $('caseVolumeStatus').textContent=message;
 $('deviceDiagnostics').hidden = busy || volume !== null || typeof window.Phone?.getDiagnosticLog !== 'function';
 syncDeviceControls();
}
$('caseVolume').oninput=()=>{
 showVolume(+$('caseVolume').value);
 $('caseVolumeStatus').textContent=+$('caseVolume').value===caseVolume?'当前充电盒音量':'点「应用音量」保存到充电盒。';
 syncDeviceControls();
};
function requestVolume(volume){
 if(!window.Phone){notice('请在 Android 应用中调节开盖音量');return;}
 if(toneBusy||volumeBusy)return;
 stopSound();
 updateCaseVolume(null,volume===null?'正在读取充电盒音量…':'正在应用音量…',true);
 try{
  if(volume===null)Phone.readCaseVolume();
  else Phone.setCaseVolume(volume);
 }catch{updateCaseVolume(null,'音量操作未开始，请重新读取。',false);}
}
$('readCaseVolume').onclick=()=>requestVolume(null);
$('applyCaseVolume').onclick=()=>requestVolume(+$('caseVolume').value);
window.updateCaseVolume=updateCaseVolume;
$('settings').onclick=()=>window.Phone?.settings();$('refresh').onclick=()=>window.Phone?.devices(false);$('scan').onclick=()=>window.Phone?.devices(true);
$('autoTarget').onclick=()=>selectTarget('');
$('changeTarget').onclick=()=>navigate('device');
window.addEventListener('resize',draw);document.addEventListener('visibilitychange',()=>{if(document.hidden)stopSound();});theme(localStorage.getItem('appearance')||'system');
try{window.Phone?.deviceSummary?.();}catch{}
navigate('edit');loadTone('clear');

