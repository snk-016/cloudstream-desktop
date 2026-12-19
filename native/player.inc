R"UI(<!doctype html>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; script-src 'unsafe-inline'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<style>
*{box-sizing:border-box}body{margin:0;color:white;user-select:none;font:600 clamp(14px,1.45vw,22px) "Segoe UI",sans-serif;--blue:#4874ff;--edge:3.3vw}
[hidden]{display:none!important}#hud{position:fixed;inset:0;background:linear-gradient(#000b,transparent 35%,transparent 54%,#000d),#0005;transition:opacity .17s}
html.noCursor,html.noCursor *{cursor:none!important}.idle #hud,.panel #hud{opacity:0;pointer-events:none}
button{background:none;border:0;padding:.55em;color:inherit;cursor:pointer;display:inline-flex;gap:.45em;align-items:center;justify-content:center;font:inherit;border-radius:.4em;transition:background .12s}
button:hover{background:#ffffff23}button:active{background:#ffffff38}button:disabled{opacity:.35;cursor:default}
:focus-visible{outline:3px solid #86aaff;outline-offset:2px}svg{width:1.6em;height:1.6em;flex:none;pointer-events:none}
header{position:absolute;top:4.5%;left:16%;right:16%;text-align:center;text-shadow:0 1px 5px black}
header div{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}#source{font-weight:400;margin-bottom:.32em}#title{font-size:1.13em}
#back,#full{position:absolute;top:4%;font-size:1.35em}#back{left:2%}#full{right:2%}
#center{position:absolute;top:47%;left:12.5%;right:12.5%;transform:translateY(-50%);display:grid;grid-template-columns:repeat(3,1fr);justify-items:center}
#center button{position:relative;padding:.2em;font-size:min(3.6vw,7vh);border-radius:50%}#center svg{width:2em;height:2em}#center #play svg{width:2.35em;height:2.35em}
#center b{font-size:.63em;position:absolute;top:51%;transform:translateY(-42%)}
#drawer{position:absolute;top:47%;right:1.5%;transform:translateY(-50%);font-size:1.45em}
#spin{position:fixed;top:47%;left:50%;width:6vw;height:6vw;margin:-3vw;border:.56vw solid var(--blue);border-top-color:transparent;border-radius:50%;animation:turn .8s linear infinite;pointer-events:none}
@keyframes turn{to{transform:rotate(360deg)}}
footer{position:absolute;bottom:4%;left:var(--edge);right:var(--edge)}
#timeline,nav,.row{display:flex;align-items:center;gap:1.1em}#timeline{font-variant-numeric:tabular-nums;margin-bottom:3vh;font-weight:500}
#rail{flex:1;position:relative}input{display:block;cursor:pointer;margin:0;appearance:none;background:transparent;height:26px;width:100%}
input::-webkit-slider-runnable-track{height:4px;background:linear-gradient(to right,var(--blue) var(--fill),#ffffff56 var(--fill))}
input::-webkit-slider-thumb{appearance:none;background:var(--blue);width:14px;height:14px;border-radius:50%;margin-top:-5px}
nav{justify-content:center;gap:1.25vw;font-size:.86em;letter-spacing:.04em}nav button{letter-spacing:inherit}#resize .caption{width:4em}nav svg{width:1.9em;height:1.9em}
#volume{width:7vw;margin-left:-1.2vw}#preview{position:absolute;bottom:34px;transform:translateX(-50%);background:#0e1017;padding:5px;text-align:center;border-radius:5px;font-size:.8em}
#preview div{width:160px;height:90px;background-size:1000% 100%;margin-bottom:4px}
#skip,#notice{position:fixed;bottom:29%;right:4%;background:#0d111add;border:1px solid #ffffffad;padding:.6em 1.1em}
#notice{top:22%;bottom:auto}#unlock{position:fixed;left:3%;top:45%;background:#111a}
aside{position:fixed;inset:0 0 0 auto;width:min(430px,100%);display:flex;flex-direction:column;background:#10121af7;box-shadow:-20px 0 60px #0006;padding:22px;font-size:16px;animation:slide .15s ease-out}
@keyframes slide{from{transform:translateX(8%);opacity:0}}
aside .row{justify-content:space-between;gap:6px}h2{font-size:23px;margin:.6em 0}#options{overflow:auto;padding:6px;scrollbar-width:thin}#options>button{justify-content:flex-start;width:100%;padding:14px;gap:13px;text-align:left}
#options .row{margin:8px 0;padding:6px 12px;background:#ffffff0b;border-radius:7px}#options .row span{flex:1}#options .row button{min-width:38px;background:#ffffff10}
.selected{background:#416bff44;color:#c6d6ff;box-shadow:inset 3px 0 var(--blue)}.thumb{width:106px;aspect-ratio:16/9;object-fit:cover;border-radius:4px}
#options small{display:block;color:#aeb6c8;padding:14px 10px;font-size:13px}#options button span{flex:1}
@media(max-width:1030px){nav .caption{display:none}#resize .caption{display:block;position:absolute;transform:translateY(1.9em);font-size:.8em}nav{gap:2vw;font-size:1em}}
@media(max-width:680px){nav{gap:0}#volume{display:none}nav button{padding:.4em}#timeline{margin-bottom:1vh}}
#recovery{position:fixed;inset:0;background:#090c13;color:white;display:grid;place-content:center;text-align:center;gap:16px}
#recovery button{background:#ffffff17;margin:5px;padding:.7em 1.2em}
#recovery>div{max-width:min(92vw,52em);overflow-wrap:anywhere}
#recovery button{max-width:85vw;overflow-wrap:anywhere}
#recovery button:hover{background:#ffffff30}
#recovery button:focus-visible{outline:2px solid white;outline-offset:2px}
#currentSource{color:#b8caff;font-size:1.2em}
#retry{background:var(--blue)!important}
.panel #recovery{pointer-events:none}
#hud button,#hud span{text-shadow:0 1px 3px #000,0 0 5px #000}#hud svg{filter:drop-shadow(0 1px 2px #000)}
</style>
<!-- Android vector paths adapted from CloudStream 5d66bbeaf3b35c0c18ad2e0b9ce6b0aea4f5241c, app/src/main/res/drawable, GPLv3. Material icons copyright Google, Apache-2.0. -->
<svg width="0" height="0" style="position:absolute"><defs>
<!-- ic_baseline_arrow_back_24 --><symbol id="i-back" viewBox="0 0 48 48">
<path fill="currentColor" d="M22,39.35 L7.95,25.3Q7.65,25.05 7.525,24.725Q7.4,24.4 7.4,24Q7.4,23.65 7.525,23.325Q7.65,23 7.95,22.75L22.05,8.6Q22.6,8.1 23.325,8.125Q24.05,8.15 24.6,8.7Q25.1,9.25 25.1,10Q25.1,10.75 24.55,11.3L13.65,22.2H38.1Q38.85,22.2 39.375,22.725Q39.9,23.25 39.9,24Q39.9,24.8 39.375,25.325Q38.85,25.85 38.1,25.85H13.65L24.65,36.8Q25.15,37.35 25.125,38.075Q25.1,38.8 24.55,39.35Q24,39.9 23.25,39.9Q22.5,39.9 22,39.35Z"/>
</symbol>
<!-- baseline_skip_previous_24 --><symbol id="i-prev" viewBox="0 0 24 24">
<path fill="currentColor" d="M6,6h2v12L6,18zM9.5,12l8.5,6L18,6z"/>
</symbol>
<!-- ic_baseline_skip_next_24 --><symbol id="i-next" viewBox="0 0 24 24">
<path fill="currentColor" d="M6,18l8.5,-6L6,6v12zM16,6v12h2V6h-2z"/>
</symbol>
<!-- ic_baseline_play_arrow_24 --><symbol id="i-play" viewBox="0 0 24 24">
<path fill="currentColor" d="M8,5v14l11,-7z"/>
</symbol>
<!-- ic_baseline_pause_24 --><symbol id="i-pause" viewBox="0 0 24 24">
<path fill="currentColor" d="M6,19h4L10,5L6,5v14zM14,5v14h4L18,5h-4z"/>
</symbol>
<!-- netflix_skip_back --><symbol id="i-left" viewBox="0 0 850.39 850.39">
<path fill="none" stroke="currentColor" stroke-width="45" d="M143.05,279.28A317.41,317.41 0,0 0,106.3 428c0,176.13 142.77,318.9 318.9,318.9S744.09,604.16 744.09,428 601.32,109.14 425.2,109.14q-14.15,0 -28,1.2"/>
<path fill="currentColor" d="M483.083,223.108l-111.666,-111.666l25.442,-25.442l111.666,111.666z"/>
<path fill="currentColor" d="M371.421,111.662l111.666,-111.666l25.442,25.442l-111.666,111.666z"/>
<path fill="currentColor" d="M398.087,223.272l-111.666,-111.666l25.442,-25.442l111.666,111.666z"/>
<path fill="currentColor" d="M286.427,111.826l111.666,-111.666l25.442,25.442l-111.666,111.666z"/>
</symbol>
<!-- netflix_skip_forward --><symbol id="i-right" viewBox="0 0 850.39 850.39">
<path fill="none" stroke="currentColor" stroke-width="45" d="M707.35,279.28A317.52,317.52 0,0 1,744.09 428c0,176.13 -142.77,318.9 -318.89,318.9S106.3,604.16 106.3,428 249.07,109.14 425.2,109.14q14.13,0 28,1.2"/>
<path fill="currentColor" d="M341.86,197.665l111.666,-111.666l25.442,25.442l-111.666,111.666z"/>
<path fill="currentColor" d="M453.524,137.111l-111.666,-111.666l25.442,-25.442l111.666,111.666z"/>
<path fill="currentColor" d="M426.864,197.831l111.666,-111.666l25.442,25.442l-111.666,111.666z"/>
<path fill="currentColor" d="M538.53,137.277l-111.666,-111.666l25.442,-25.442l111.666,111.666z"/>
</symbol>
<!-- ic_baseline_playlist_play_24 --><symbol id="i-source" viewBox="0 0 24 24">
<path fill="currentColor" d="M3,10h11v2h-11z"/>
<path fill="currentColor" d="M3,6h11v2h-11z"/>
<path fill="currentColor" d="M3,14h7v2h-7z"/>
<path fill="currentColor" d="M16,13l0,8l6,-4z"/>
</symbol>
<!-- ic_outline_subtitles_24 --><symbol id="i-subs" viewBox="0 0 24 24">
<path fill="currentColor" d="M20,4L4,4c-1.1,0 -2,0.9 -2,2v12c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2L22,6c0,-1.1 -0.9,-2 -2,-2zM20,18L4,18L4,6h16v12zM6,10h2v2L6,12zM6,14h8v2L6,16zM16,14h2v2h-2zM10,10h8v2h-8z"/>
</symbol>
<!-- ic_baseline_speed_24 --><symbol id="i-speed" viewBox="0 0 24 24">
<path fill="currentColor" d="M20.38,8.57l-1.23,1.85a8,8 0,0 1,-0.22 7.58L5.07,18A8,8 0,0 1,15.58 6.85l1.85,-1.23A10,10 0,0 0,3.35 19a2,2 0,0 0,1.72 1h13.85a2,2 0,0 0,1.74 -1,10 10,0 0,0 -0.27,-10.44zM10.59,15.41a2,2 0,0 0,2.83 0l5.66,-8.49 -8.49,5.66a2,2 0,0 0,0 2.83z"/>
</symbol>
<!-- ic_baseline_aspect_ratio_24 --><symbol id="i-resize" viewBox="0 0 24 24">
<path fill="currentColor" d="M19,12h-2v3h-3v2h5v-5zM7,9h3L10,7L5,7v5h2L7,9zM21,3L3,3c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h18c1.1,0 2,-0.9 2,-2L23,5c0,-1.1 -0.9,-2 -2,-2zM21,19.01L3,19.01L3,4.99h18v14.02z"/>
</symbol>
<!-- ic_baseline_equalizer_24 --><symbol id="i-audio" viewBox="0 0 960 960">
<path fill="currentColor" d="M160,800v-320h160v320L160,800ZM400,800v-640h160v640L400,800ZM640,800v-440h160v440L640,800Z"/>
</symbol>
<!-- ic_baseline_volume_up_24 --><symbol id="i-vol" viewBox="0 0 24 24">
<path fill="currentColor" d="M3,9v6h4l5,5L12,4L7,9L3,9zM16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02zM14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z"/>
</symbol>
<!-- ic_baseline_volume_mute_24 --><symbol id="i-mute" viewBox="0 0 24 24">
<path fill="currentColor" d="M7,9v6h4l5,5V4l-5,5H7z"/>
</symbol>
<!-- baseline_list_alt_24 --><symbol id="i-episodes" viewBox="0 0 24 24">
<path fill="currentColor" d="M19,5v14L5,19L5,5h14m1.1,-2L3.9,3c-0.5,0 -0.9,0.4 -0.9,0.9v16.2c0,0.4 0.4,0.9 0.9,0.9h16.2c0.4,0 0.9,-0.5 0.9,-0.9L21,3.9c0,-0.5 -0.5,-0.9 -0.9,-0.9zM11,7h6v2h-6L11,7zM11,11h6v2h-6v-2zM11,15h6v2h-6zM7,7h2v2L7,9zM7,11h2v2L7,13zM7,15h2v2L7,17z"/>
</symbol>
<!-- baseline_fullscreen_24 --><symbol id="i-full" viewBox="0 0 24 24">
<path fill="currentColor" d="M7,14L5,14v5h5v-2L7,17v-3zM5,10h2L7,7h3L10,5L5,5v5zM17,17h-3v2h5v-5h-2v3zM14,5v2h3v3h2L19,5h-5z"/>
</symbol>
<!-- baseline_fullscreen_exit_24 --><symbol id="i-exit" viewBox="0 0 24 24">
<path fill="currentColor" d="M5,16h3v3h2v-5L5,14v2zM8,8L5,8v2h5L10,5L8,5v3zM14,19h2v-3h3v-2h-5v5zM16,8L16,5h-2v5h5L19,8h-3z"/>
</symbol>
<!-- ic_baseline_close_24 --><symbol id="i-close" viewBox="0 0 24 24">
<path fill="currentColor" d="M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 12,13.41 17.59,19 19,17.59 13.41,12z"/>
</symbol>
<!-- ic_baseline_check_24 --><symbol id="i-check" viewBox="0 0 24 24">
<path fill="currentColor" d="M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z"/>
</symbol>
<!-- video_locked --><symbol id="i-lock" viewBox="0 0 850.39 850.39">
<path fill="none" stroke="currentColor" stroke-width="60" d="M241.88,422.73h366.79v270h-366.79z"/>
<path fill="none" stroke="currentColor" stroke-width="60" d="M426.51,532.77h0.01v49.88h-0.01z"/>
<path fill="none" stroke="currentColor" stroke-width="60" d="M299.75,260a127.5,127.5 0,0 1,255 0"/>
<path fill="none" stroke="currentColor" stroke-width="60" d="M554.75,253.39L554.75,399.39"/>
<path fill="none" stroke="currentColor" stroke-width="60" d="M299.75,250.89L299.75,396.89"/>
</symbol>
<!-- video_unlocked --><symbol id="i-unlock" viewBox="0 0 850.39 850.39">
<path fill="none" stroke="currentColor" stroke-width="60" d="M241.88,422.73h366.79v270h-366.79z"/>
<path fill="none" stroke="currentColor" stroke-width="60" d="M426.51,532.77h0.01v49.88h-0.01z"/>
<path fill="none" stroke="currentColor" stroke-width="60" d="M299.75,260a127.5,127.5 0,0 1,255 0"/>
<path fill="none" stroke="currentColor" stroke-width="60" d="M554.75,253.39L554.75,399.39"/>
</symbol>
<!-- ic_baseline_keyboard_arrow_left_24 --><symbol id="i-chevron" viewBox="0 0 24 24">
<path fill="currentColor" d="M13.3,17.3 L8.7,12.7Q8.55,12.55 8.488,12.375Q8.425,12.2 8.425,12Q8.425,11.8 8.488,11.625Q8.55,11.45 8.7,11.3L13.3,6.7Q13.575,6.425 14,6.425Q14.425,6.425 14.7,6.7Q14.975,6.975 14.975,7.4Q14.975,7.825 14.7,8.1L10.8,12L14.7,15.9Q14.975,16.175 14.975,16.6Q14.975,17.025 14.7,17.3Q14.425,17.575 14,17.575Q13.575,17.575 13.3,17.3Z"/>
</symbol>
</defs></svg>
<section id="hud">
<button id="back"></button><button id="full"></button>
<header><div id="source" dir="auto"></div><div id="title" dir="auto"></div></header>
<div id="center"><button id="left"></button><button id="play"></button><button id="right"></button></div>
<button id="drawer"></button>
<footer>
<div id="timeline"><button id="opening" hidden>Skip opening +85s</button><span id="elapsed">00:00</span><div id="rail"><div id="preview" hidden><div hidden></div><span></span></div>
<input id="bar" type="range" min="0" max="1000" value="0" aria-label="Seek"></div><span id="duration">00:00</span></div>
<nav id="tools"></nav></footer></section>
<div id="stall" hidden style="position:fixed;top:32%;left:50%;transform:translateX(-50%);background:#101522ee;padding:1em;border-radius:10px">Buffering… <button id="alternates">Sources</button> <button id="again">Retry</button> <button id="returnBack">Back</button></div>
<div id="spin"></div><button id="skip" hidden></button><button id="unlock" hidden></button>
<div id="notice" hidden></div>
<div id="recovery" hidden role="status">
 <div id="currentSource"></div>
 <div id="reason"></div>
 <div><button id="restore" hidden></button><button id="retry">Retry</button><button id="cancel">Cancel</button><button id="choices">Sources</button><button id="otherEpisodes" hidden>Episodes</button><button id="leave">Back</button></div>
</div>
<aside id="menu" hidden role="dialog" aria-modal="true" aria-labelledby="heading"><div class="row"><h2 id="heading"></h2><button id="close"></button></div><div id="options"></div></aside>
<script>
'use strict';
const $=id=>document.getElementById(id),bridge=window.chrome.webview,send=n=>bridge.postMessage(String(n));
let meta={sources:[],episodes:[],episode:-1},s={paused:true,subs:[],audio:[]},panel='',locked=false,drag=false,timeout,prior,signature='';
function icon(name){
 const svg=document.createElementNS('http://www.w3.org/2000/svg','svg'),use=document.createElementNS(svg.namespaceURI,'use');
 use.setAttribute('href','#i-'+name);svg.append(use);return svg
}
function symbol(b,key,text){
 if(b.dataset.key===key)return;
 b.dataset.key=key;if(b.parentNode.id!=='center')b.title=text;b.setAttribute('aria-label',text);b.replaceChildren(icon(key))
}
function button(id,key,text,action,caption=false){
 let b=$(id);if(!b){b=document.createElement('button');b.id=id;$('tools').append(b)}
 symbol(b,key,text);b.onclick=()=>typeof action==='function'?action():send(action);
 if(caption){let span=document.createElement('span');span.className='caption';span.textContent=text;b.append(span)}
 return b
}
button('back','back','Back',7);button('full','full','Fullscreen (F11)',5);
for(const [key,code] of [['left',2],['right',3]]){
 let b=button(key,key,key==='left'?'Rewind 10 seconds':'Forward 10 seconds',code);
 let n=document.createElement('b');n.textContent='10';b.append(n)
}
button('play','play','Play',1);button('drawer','chevron','Episodes',()=>openPanel('Episodes'));
button('mute','vol','Mute (M)',4);
let volume=document.createElement('input');volume.type='range';volume.max='100';volume.id='volume';volume.setAttribute('aria-label','Volume');volume.oninput=()=>send(1200+Number(volume.value));$('tools').append(volume);
button('prev','prev','Previous episode',10);
button('lock','unlock','Lock',()=>lock(true),true);
button('resize','resize','Fit',9,true);
button('sources','source','Source',()=>openPanel('Source'),true);
button('subs','subs','Subtitles',()=>openPanel('Subtitles'),true);
button('audio','audio','Audio',()=>openPanel('Audio'),true);
button('speed','speed','Speed',()=>openPanel('Speed'),true);
button('episodes','episodes','Episodes',()=>openPanel('Episodes'),true);
button('next','next','Next episode',11);
button('unlock','lock','Unlock',()=>lock(false));button('close','close','Close',closePanel);
$('opening').onclick=()=>send(19);
$('alternates').onclick=()=>openPanel('Source');
$('again').onclick=()=>send(33);
$('returnBack').onclick=()=>send(7);
$('skip').onclick=()=>send(13);
let recovering=false;
$('retry').onclick=()=>send(33);
$('cancel').onclick=()=>send(34);
$('choices').onclick=()=>openPanel('Source');
$('otherEpisodes').onclick=()=>openPanel('Episodes');
$('leave').onclick=()=>send(7);
function lock(on){locked=on;$('unlock').hidden=!on;wake();if(on)$('unlock').focus()}
let single, doubleTime=500, held=false, surfaceDown=false;
function visible(on){
 document.body.classList.toggle('idle',!on);
 $('hud').inert=!on||!!panel;
 const hide=!!s.full&&!on&&!panel&&!drag&&!held&&document.hasFocus();
 const root=document.documentElement;
 if(root.classList.contains('noCursor')!==hide){
  root.classList.toggle('noCursor',hide);send(hide?31:32)
 }
}
function hideControls(){clearTimeout(timeout);visible(false);preview.hidden=true}
function wake(){
 if(recovering){clearTimeout(timeout);visible(true);$('hud').inert=true;return}
 clearTimeout(timeout);visible(!locked);
 if(!locked&&!panel&&!held&&!drag&&document.hasFocus()&&(!s.paused||s.full))
  timeout=setTimeout(hideControls,3000)
}
function cancelClick(){clearTimeout(single);single=undefined}
function openPanel(name){
 if(recovering&&(name==='Source'||name==='Episodes'))send(35);
 prior=document.activeElement;panel=name;signature='';$('menu').hidden=false;
 document.body.classList.add('panel');$('heading').textContent=name;wake();render();
 const focus=(name==='Episodes'&&$('options').querySelector('button[data-playing]'))||$('options').querySelector('.selected,button')||$('close');focus.focus();focus.scrollIntoView({block:'nearest'})
}
function closePanel(){
 panel='';$('menu').hidden=true;document.body.classList.remove('panel');wake();prior?.focus();render()
}
function renderPanel(){
 const key=JSON.stringify([panel,s.audio,s.subs,s.aid,s.sid,s.delay,s.style,s.scale,s.auto,s.manualOpening,s.speed,meta.episode,meta.source]);
 if(key===signature)return;signature=key;
 const area=$('options'),old=[...area.querySelectorAll('button')].indexOf(document.activeElement),scroll=area.scrollTop;
 area.replaceChildren();
 function note(text){let n=document.createElement('small');n.textContent=text;area.append(n)}
 function option(text,code,selected=false,ep=null){
  let b=document.createElement('button');area.append(b);
  if(ep?.image){let img=document.createElement('img');img.className='thumb';img.src='data:image/jpeg;base64,'+ep.image;b.append(img)}
  let label=document.createElement('span');label.dir='auto';label.textContent=text;b.append(label);
  b.classList.toggle('selected',selected);b.setAttribute('aria-pressed',String(selected));
  if(ep?.watched||(!ep&&selected))b.append(icon('check'));
  if(ep?.watched)b.title='Watched';
  if(ep&&selected)b.dataset.playing='true';
  b.onclick=()=>{send(code);if(code>=2997&&code<=2999){area.inert=true;return}if(code!==12 && code!==14)closePanel()}
 }
 function adjust(text,minus,plus){
  let r=document.createElement('div');r.className='row';let t=document.createElement('span');t.textContent=text;r.append(t);
  for(let code of [minus,plus]){let b=document.createElement('button');b.textContent=code===minus?'−':'+';b.onclick=()=>send(code);r.append(b)}area.append(r)
 }
 switch(panel){
 case 'Source':note('Source and quality');meta.sources.forEach((name,i)=>option(name+(meta.failed?.includes(i)?' · Failed':''),1400+i,i===meta.source));break;
 case 'Episodes':
  option('Auto-play next episode',12,s.auto);note(meta.title);
  option('Reverse episode order',2997);
  note((meta.offset+1)+'–'+(meta.offset+meta.episodes.length)+' of '+meta.count);
  if(meta.offset>0)option('Previous page',2998);
  if(meta.offset+meta.episodes.length<meta.count)option('Next page',2999);
  meta.episodes.forEach((ep,i)=>option(ep.name,2000+i,meta.offset+i===meta.episode,ep));break;
 case 'Subtitles':
  option('Off',1500,s.sid<0);s.subs.forEach((name,i)=>option(name,1501+i,s.sid===i));
  adjust('Sync   '+(s.delay/1000).toFixed(1)+' s',15,16);adjust('Size   '+s.scale+'%',27,28);
  option('Style   '+['White','Yellow','Dark background'][s.style],14);break;
 case 'Audio':s.audio.forEach((name,i)=>option(name,1600+i,s.aid===i));if(!s.audio.length)note('No audio tracks');break;
 case 'Speed':
  [.5,.75,1,1.25,1.5,1.75,2].forEach((rate,i)=>option(rate+'×',20+i,s.speed===rate));
  if(s.manualOpening)option('Skip opening (+85 seconds)',19);
  break
 }
 area.scrollTop=scroll;if(old>=0)area.querySelectorAll('button')[old]?.focus({preventScroll:true})
}
const time=ms=>{const n=Math.floor((ms||0)/1000),pad=x=>String(x).padStart(2,'0');return (n>=3600?Math.floor(n/3600)+':':'')+pad(Math.floor(n/60)%60)+':'+pad(n%60)};
function slider(b,v){b.value=v;b.style.setProperty('--fill',100*v/b.max+'%')}
function render(){
 const series=meta.episode>=0;
 $('source').textContent=[meta.sources[meta.source]?.replace(/ · [0-9]+p$/,''),s.height?'Decoded '+s.height+'p':''].filter(Boolean).join(' - ');
 $('title').textContent=meta.title+(series?'  ·  '+meta.playing:'');
 $('prev').hidden=$('next').hidden=$('episodes').hidden=$('drawer').hidden=!series;
 $('prev').disabled=meta.episode<=0;$('next').disabled=meta.episode+1>=meta.count;
 $('opening').hidden=!s.manualOpening||!!s.skip;
 $('stall').hidden=!s.stalled||!!panel||locked;
 $('spin').hidden=!s.buffering;$('play').style.visibility=s.buffering?'hidden':'visible';
 symbol($('play'),s.paused?'play':'pause',s.paused?'Play':'Pause');
 symbol($('mute'),s.muted?'mute':'vol',s.muted?'Unmute':'Mute');
 symbol($('full'),s.full?'exit':'full',s.full?'Exit fullscreen':'Fullscreen');
 $('speed').title=s.speed+'×';
 if(!drag){slider($('bar'),s.duration?1000*s.position/s.duration:0);$('elapsed').textContent=time(s.position)}
 $('duration').textContent=time(s.duration);slider(volume,s.volume||0);
 $('skip').hidden=!s.skip||locked||!!panel;$('skip').textContent='Skip '+s.skip;
 $('notice').hidden=!s.notice;$('notice').textContent=s.notice||'';
 if(panel)renderPanel()
}
bridge.addEventListener('message',e=>{
 if(e.data.sources){
  const changed=meta.offset!==e.data.offset;
  meta=e.data;signature='';$('options').inert=false;
  if(panel)renderPanel();
  if(changed&&panel==='Episodes'){
   $('options').scrollTop=0;
   $('options').querySelector('button')?.focus()
  }
  return
 }
 if(e.data.recovery){
  $('stall').hidden=true;
  const first=!recovering,waiting=e.data.waiting;
  recovering=true;cancelClick();locked=drag=false;wake();
  if(panel&&panel!=='Source'&&panel!=='Episodes')closePanel();
  $('recovery').hidden=false;$('hud').inert=true;
  $('currentSource').textContent=e.data.current||'';
  $('otherEpisodes').hidden=!e.data.series;
  const restore=$('restore'),index=e.data.restore;
  restore.hidden=!Number.isInteger(index);
  restore.textContent=restore.hidden?'':'Return to '+e.data.restoreName;
  restore.onclick=restore.hidden?null:()=>send(1400+index);
  $('reason').textContent=e.data.recovery;
  $('retry').hidden=!waiting;$('cancel').hidden=waiting;
  if(!panel&&(first||document.activeElement.hidden))$(waiting?'retry':'cancel').focus();
  return
 }
 if(e.data.doubleTime){doubleTime=e.data.doubleTime;return}
 if(e.data.nativeMove){wake();return}
 if(recovering){
  recovering=false;$('recovery').hidden=true;
  if(panel)closePanel();wake()
 }
 const changed=s.paused!==e.data.paused||s.full!==e.data.full;
 if(s.resize!==e.data.resize){
  const resize=$('resize');
  resize.querySelector('span').textContent=e.data.resize;
  resize.title='Resize (R) · '+e.data.resize;
  resize.setAttribute('aria-label',resize.title)
 }
 s=e.data;render();if(changed){cancelClick();wake()}
});
const bar=$('bar'),preview=$('preview');
bar.oninput=()=>{drag=true;slider(bar,+bar.value);$('elapsed').textContent=time(s.duration*bar.value/1000);wake()};
bar.onchange=()=>{drag=false;send(100+Number(bar.value));wake()};
bar.onpointercancel=()=>drag=false;
bar.onpointermove=e=>{
 const rect=bar.getBoundingClientRect(),f=Math.min(1,Math.max(0,(e.clientX-rect.x)/rect.width));
 preview.hidden=false;preview.style.left=Math.min(rect.width-75,Math.max(75,f*rect.width))+'px';
 preview.lastElementChild.textContent=time(f*s.duration);let img=preview.firstElementChild;
 img.hidden=!meta.strip;if(meta.strip){img.style.backgroundImage='url(data:image/jpeg;base64,'+meta.strip+')';img.style.backgroundPosition=Math.min(9,Math.floor(f*10))*100/9+'% 0'}
};
bar.onpointerleave=()=>preview.hidden=true;
// An inert HUD leaves the document root as the hit target.
function surface(t){return !recovering&&!t.closest('button,input,footer,aside,#notice')}
window.onpointermove=wake;
window.onpointerdown=e=>{
 surfaceDown=e.button===0&&!panel&&!locked&&surface(e.target);
 held=true;clearTimeout(timeout);
 if(!surfaceDown){cancelClick();wake()}
};
window.onpointerup=()=>{held=false;if(!surfaceDown)wake()};
window.onpointercancel=window.onblur=()=>{
 held=drag=surfaceDown=false;cancelClick();wake()
};
window.onfocus=wake;
window.onclick=e=>{
 if(panel){if(!$('menu').contains(e.target)&&!e.target.closest('button'))closePanel();return}
 if(!surfaceDown||locked||!surface(e.target)||!e.detail){wake();return}
 surfaceDown=false;
 // Wait for the OS double-click interval before changing the hit target.
 if(e.detail===2&&single!==undefined){cancelClick();wake();send(5);return}
 cancelClick();
 const hidden=document.body.classList.contains('idle');
 single=setTimeout(()=>{single=undefined;if(hidden)wake();else hideControls()},doubleTime)
};
window.onkeydown=e=>{
 cancelClick();wake();
 if(e.code==='Escape'){e.preventDefault();if(panel)closePanel();else if(locked)lock(false);else send(6);return}
 if(locked)return;
 if(panel){
  const buttons=[...$('menu').querySelectorAll('button')];
  if(['ArrowDown','ArrowUp','Tab'].includes(e.code)){e.preventDefault();buttons[(buttons.indexOf(document.activeElement)+(e.code==='ArrowUp'||e.shiftKey?-1:1)+buttons.length)%buttons.length].focus()}
  return
 }
 if(recovering){
  if(e.code==='KeyS')openPanel('Source');
  if(e.code==='KeyE'&&!$('otherEpisodes').hidden)openPanel('Episodes');
  if(e.code==='Tab'){
   const buttons=[...$('recovery').querySelectorAll('button:not([hidden])')];
   e.preventDefault();buttons[(buttons.indexOf(document.activeElement)+(e.shiftKey?-1:1)+buttons.length)%buttons.length].focus()
  }
  return
 }
 if(e.target.tagName==='INPUT'&&e.code.startsWith('Arrow'))return;
 const command={Space:1,ArrowLeft:2,ArrowRight:3,KeyM:4,F11:5,KeyF:5,KeyR:9,KeyP:10,KeyN:11,ArrowUp:30,ArrowDown:29}[e.code];
 if(command){e.preventDefault();if(!e.repeat||command>=29)send(command)}
 const name={KeyS:'Source',KeyT:'Subtitles',KeyA:'Audio',KeyE:'Episodes',KeyV:'Speed'}[e.code];
 if(name&&(name!=='Episodes'||meta.episode>=0))openPanel(name)
};
send(8)
</script>)UI"
