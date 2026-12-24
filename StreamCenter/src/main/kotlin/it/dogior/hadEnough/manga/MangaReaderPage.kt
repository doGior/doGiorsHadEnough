package it.dogior.hadEnough.manga

/**
 * Interface of the manga player: one local page with its own style and script, no external resources.
 * It only shows the page images it is given and talks to [MangaReaderDialog] through the "SC" bridge
 * (from the page) and the "Reader" object (towards the page). No dollar signs here: Kotlin would
 * read them as templates.
 */
internal object MangaReaderPage {
    const val ORIGIN = "https://reader.streamcenter.invalid/"

    const val HTML = """<!doctype html>
<html lang="it"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src https: http:; style-src 'unsafe-inline'; script-src 'unsafe-inline'">
<style>
:root{--bg:#0d1416;--surface:#1a2629;--sunken:#0a1012;--text:#eaf3f2;--muted:#93a9a8;--stroke:#2a3a3d;--accent:#5fd0c5;--tile:#1c4541;--danger:#ff8a7a;
--page:#000;--ink:#fff;--it:0px;--ir:0px;--ib:0px;--il:0px}
*{box-sizing:border-box;margin:0;padding:0;-webkit-tap-highlight-color:transparent}
html,body{height:100%;overflow:hidden;background:var(--page);color:var(--text);font:400 15px/1.35 sans-serif;-webkit-user-select:none;user-select:none;-webkit-text-size-adjust:100%}
button{font:inherit;color:inherit;background:none;border:0;outline:0;cursor:pointer}
svg{display:block;width:24px;height:24px;fill:none;stroke:currentColor;stroke-width:1.9;stroke-linecap:round;stroke-linejoin:round}
.hide{display:none!important}
.cond{font-family:sans-serif-condensed,"Roboto Condensed",sans-serif}

#stage,#strip{position:fixed;top:0;left:0;right:0;bottom:0;background:var(--page)}
#stage{overflow:hidden;touch-action:none}
.slide{position:absolute;top:0;left:0;width:100%;height:100%;overflow:hidden;will-change:transform}
.slide img{position:absolute;top:0;left:0;transform-origin:0 0;will-change:transform;max-width:none}
#strip{overflow:auto;-webkit-overflow-scrolling:touch;touch-action:pan-x pan-y}
#strip::-webkit-scrollbar{display:none}
#roll{margin:0 auto}
.item{position:relative;width:100%;min-height:130vw}
.item.sized{min-height:0}
.item img{display:block;width:100%;height:auto}
.wait,.broken{position:absolute;top:0;left:0;right:0;bottom:0;display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center;color:var(--ink);padding:32px}
.item .wait,.item .broken{height:60vh;max-height:100%;bottom:auto}
.ring{width:34px;height:34px;border-radius:50%;border:3px solid var(--accent);border-top-color:transparent;animation:spin .9s linear infinite}
@keyframes spin{to{transform:rotate(360deg)}}
.broken p{opacity:.75;margin-bottom:16px}
.cta{min-height:48px;padding:0 24px;border-radius:12px;background:var(--accent);color:var(--sunken);font-weight:700}

.end{display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center;padding:48px 28px calc(48px + var(--ib));color:var(--ink)}
.slide .end{position:absolute;top:0;left:0;right:0;bottom:0}
#strip .end{min-height:70vh}
.end .was{opacity:.6;margin-bottom:28px;max-width:30em}
.end .next{font-size:26px;line-height:1.2;font-weight:700;max-width:16em;margin-bottom:24px;overflow-wrap:anywhere}

#dim{position:fixed;top:0;left:0;right:0;bottom:0;background:#000;opacity:0;pointer-events:none}
#num{position:fixed;left:0;right:0;bottom:calc(8px + var(--ib));text-align:center;font-size:13px;font-weight:700;color:#fff;text-shadow:0 0 3px #000,0 0 3px #000,0 1px 5px #000;pointer-events:none;transition:opacity .15s}

.bar{position:fixed;left:0;right:0;background:var(--bg);transition:transform .2s ease-out,visibility .2s;z-index:5}
#top{top:0;padding:var(--it) calc(4px + var(--ir)) 0 calc(4px + var(--il));display:flex;align-items:center;min-height:calc(60px + var(--it))}
#bottom{bottom:0;padding:10px calc(8px + var(--ir)) calc(12px + var(--ib)) calc(8px + var(--il))}
body.quiet #top{transform:translateY(-101%);visibility:hidden}
body.quiet #bottom{transform:translateY(101%);visibility:hidden}
body:not(.quiet) #num{opacity:0}
.ic{flex:none;width:48px;height:48px;border-radius:12px;display:flex;align-items:center;justify-content:center;color:var(--text)}
.ic:active{background:var(--surface)}
.ic:disabled{opacity:.28}
.head{flex:1;min-width:0;padding:8px 6px}
.head div{white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
#book{font-size:18px;font-weight:700;line-height:1.25}
#chap{font-size:13px;color:var(--muted)}
#count{text-align:center;font-size:14px;color:var(--muted);margin-bottom:2px}
#count b{color:var(--text)}
.scrub{display:flex;align-items:center;max-width:900px;margin:0 auto}
/* Il taglio del volume: una lamella per pagina */
#edge{flex:1;min-width:0;height:48px;margin:0 4px;border-radius:10px;display:flex;align-items:center;touch-action:none;outline:0}
#edge i{flex:1;height:18px;margin:0 .6px;min-width:0;background:var(--stroke);border-radius:1px;transition:height .12s}
#edge.many i{margin:0;border-radius:0;border-right:1px solid var(--bg)}
#edge.dense i{border-right:0}
#edge i.on{background:var(--accent);opacity:.62}
#edge i.near{height:25px}
#edge i.now{height:36px;background:var(--accent);opacity:1;min-width:4px;border-radius:2px}
.rtl #edge{flex-direction:row-reverse}

#shade{position:fixed;top:0;left:0;right:0;bottom:0;background:#000;opacity:0;visibility:hidden;transition:opacity .2s,visibility .2s;z-index:8}
.sheet{position:fixed;left:0;right:0;bottom:0;max-height:78%;background:var(--bg);border-radius:20px 20px 0 0;display:flex;flex-direction:column;transform:translateY(102%);visibility:hidden;transition:transform .24s cubic-bezier(.2,.8,.3,1),visibility .24s;z-index:9;padding-bottom:var(--ib)}
.sheet.open{transform:none;visibility:visible}
#shade.open{opacity:.55;visibility:visible}
.sheet h2{font-size:21px;padding:20px 20px 12px;font-weight:700}
.scroll{overflow-y:auto;overscroll-behavior:contain;touch-action:pan-y}
@media (min-width:700px){.sheet{left:auto;top:0;width:400px;max-height:none;border-radius:20px 0 0 20px;transform:translateX(102%);padding-right:var(--ir);padding-top:var(--it)}}
.row{display:flex;align-items:center;width:100%;min-height:54px;padding:8px 20px;text-align:left}
.row span:first-child{flex:1;min-width:0;overflow-wrap:anywhere}
.row em{flex:none;font-style:normal;font-size:13px;color:var(--muted);margin-left:14px}
.row em svg{width:18px;height:18px}
.row.done span:first-child{color:var(--muted)}
.row.cur{background:var(--tile);color:var(--accent);font-weight:700}
.row.cur em{color:var(--accent)}
.row:active{background:var(--surface)}
#opts .scroll{padding:0 20px 24px}
.opt{margin-top:18px}
.opt:first-child{margin-top:0}
.opt>label{display:block;margin-bottom:8px;color:var(--muted);font-size:14px}
.seg{display:flex;background:var(--sunken);border-radius:12px;padding:4px}
.seg button{flex:1;min-width:0;min-height:44px;border-radius:9px;color:var(--muted);padding:6px 4px;font-size:14px;line-height:1.2}
.seg button.on{background:var(--tile);color:var(--accent);font-weight:700}
.seg svg{margin:4px auto 5px;width:26px;height:26px}
input[type=range]{-webkit-appearance:none;appearance:none;width:100%;height:44px;background:none;outline:0}
input[type=range]::-webkit-slider-runnable-track{height:6px;border-radius:3px;background:var(--stroke)}
input[type=range]::-webkit-slider-thumb{-webkit-appearance:none;width:24px;height:24px;margin-top:-9px;border-radius:50%;background:var(--accent)}
#veil{position:fixed;top:0;left:0;right:0;bottom:0;background:var(--page);color:var(--ink);display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center;padding:32px;z-index:3}
#veil p{margin-top:20px;max-width:26em;overflow-wrap:anywhere}
#veil .cta{margin-top:20px}
#veil .ring{width:42px;height:42px}
.keys button:focus,.keys #edge:focus,.keys input:focus{box-shadow:0 0 0 3px var(--accent)}
.keys .row:focus{box-shadow:inset 0 0 0 3px var(--accent)}
.keys .cta:focus{box-shadow:0 0 0 3px var(--page),0 0 0 6px var(--accent)}
@media (prefers-reduced-motion:reduce){.bar,.sheet,#shade{transition:none}}
</style></head>
<body class="quiet">
<div id="stage"></div>
<div id="strip" class="hide"><div id="roll"></div></div>
<div id="dim"></div>
<div id="num"></div>
<div id="veil"><div class="ring"></div><p></p><button class="cta hide">Riprova</button></div>
<div id="top" class="bar">
 <button class="ic" id="close" aria-label="Chiudi"><svg viewBox="0 0 24 24"><path d="M15 5l-7 7 7 7"/></svg></button>
 <div class="head"><div id="book" class="cond"></div><div id="chap"></div></div>
 <button class="ic" id="bList" aria-label="Capitoli"><svg viewBox="0 0 24 24"><path d="M9 6h11M9 12h11M9 18h11M4.5 6h.01M4.5 12h.01M4.5 18h.01"/></svg></button>
 <button class="ic" id="bOpts" aria-label="Impostazioni di lettura"><svg viewBox="0 0 24 24"><path d="M4 8h9M19 8h1M4 16h1M11 16h9"/><circle cx="16" cy="8" r="2.6"/><circle cx="8" cy="16" r="2.6"/></svg></button>
</div>
<div id="bottom" class="bar">
 <div id="count" class="cond"></div>
 <div class="scrub">
  <button class="ic" id="chL"><svg viewBox="0 0 24 24"><path d="M17 6l-7 6 7 6zM6 6v12"/></svg></button>
  <div id="edge" tabindex="0" role="slider" aria-label="Pagina"></div>
  <button class="ic" id="chR"><svg viewBox="0 0 24 24"><path d="M7 6l7 6-7 6zM18 6v12"/></svg></button>
 </div>
</div>
<div id="shade"></div>
<div id="list" class="sheet"><h2 class="cond">Capitoli</h2><div class="scroll"></div></div>
<div id="opts" class="sheet"><h2 class="cond">Impostazioni di lettura</h2><div class="scroll">
 <div class="opt"><label>Direzione</label><div class="seg" data-k="mode">
  <button data-v="ltr"><svg viewBox="0 0 24 24"><rect x="3" y="5" width="7" height="14" rx="1"/><path d="M13 12h8M18 9l3 3-3 3"/></svg>Verso destra</button>
  <button data-v="rtl"><svg viewBox="0 0 24 24"><rect x="14" y="5" width="7" height="14" rx="1"/><path d="M11 12H3M6 9l-3 3 3 3"/></svg>Verso sinistra</button>
  <button data-v="v"><svg viewBox="0 0 24 24"><rect x="4" y="3" width="8" height="8" rx="1"/><path d="M4 21v-6a1 1 0 0 1 1-1h6a1 1 0 0 1 1 1v6M18 4v16M15 17l3 3 3-3"/></svg>Verticale</button></div></div>
 <div class="opt" id="oFit"><label>Pagina</label><div class="seg" data-k="fit"><button data-v="page">Intera</button><button data-v="width">Larga quanto lo schermo</button></div></div>
 <div class="opt"><label>Sfondo</label><div class="seg" data-k="bg"><button data-v="black">Nero</button><button data-v="gray">Grigio</button><button data-v="white">Bianco</button></div></div>
 <div class="opt"><label>Numero di pagina</label><div class="seg" data-k="number"><button data-v="on">Visibile</button><button data-v="off">Nascosto</button></div></div>
 <div class="opt"><label>Luminosità della pagina</label><input id="light" type="range" min="20" max="100" step="5"></div>
</div></div>
<script>
(function(){
'use strict';
var B=window.SC||{};
function call(name){var a=[].slice.call(arguments,1);try{if(B[name])B[name].apply(B,a);}catch(e){}}
function byId(i){return document.getElementById(i);}
function el(tag,cls,text){var e=document.createElement(tag);if(cls)e.className=cls;if(text!=null)e.textContent=text;return e;}
var stage=byId('stage'),strip=byId('strip'),roll=byId('roll'),veil=byId('veil'),edge=byId('edge'),body=document.body;
var S={title:'',chapters:[],ch:0,pages:[],page:0,busy:false,want:null,modeSet:false,back:false};
var P={mode:'ltr',fit:'page',bg:'black',number:'on',light:100};
var W=innerWidth,H=innerHeight;
function vertical(){return P.mode==='v';}
function sign(){return P.mode==='rtl'?-1:1;}
function clamp(v,a,b){return v<a?a:v>b?b:v;}
function quiet(){return body.classList.contains('quiet');}

/* ---------- pagine ---------- */
function loadInto(box,index,done){
  var url=S.pages[index],img=new Image();
  var wait=el('div','wait');wait.appendChild(el('div','ring'));box.appendChild(wait);
  img.alt='Pagina '+(index+1);img.draggable=false;
  img.onload=function(){if(img.dead)return;if(wait.parentNode)box.removeChild(wait);img.style.visibility='';done(img);};
  img.onerror=function(){
    if(img.dead)return;
    if(img.parentNode)box.removeChild(img);if(wait.parentNode)box.removeChild(wait);
    var b=el('div','broken'),r=el('button','cta','Riprova');
    b.appendChild(el('p',null,'Pagina '+(index+1)+' non caricata'));b.appendChild(r);
    r.onclick=function(ev){ev.stopPropagation();box.removeChild(b);call('retry',url);loadInto(box,index,done);};
    box.appendChild(b);
  };
  img.style.visibility='hidden';box.appendChild(img);img.src=url;
  return img;
}
function dropImages(box){var l=box.querySelectorAll('img');for(var i=0;i<l.length;i++){l[i].dead=true;l[i].removeAttribute('src');}}
function endCard(){
  var c=el('div','end'),n=S.chapters[S.ch+1];
  c.appendChild(el('div','was','Hai finito '+S.chapters[S.ch].t));
  c.appendChild(el('div','next cond',n?n.t:'Non ci sono altri capitoli'));
  var b=el('button','cta',n?'Leggi il prossimo':'Chiudi');
  b.onclick=function(ev){ev.stopPropagation();if(n)goChapter(S.ch+1,'start');else call('close');};
  c.appendChild(b);return c;
}

/* ---------- lettura a pagine ---------- */
var slides={},pos=0,anim=0;
function count(){return S.pages.length;}
function slideAt(i){
  if(i<0||i>count())return null;
  if(slides[i])return slides[i];
  var e=el('div','slide'),s={e:e,i:i,k:1,x:0,y:0,nw:0,nh:0,w:0,h:0,img:null};
  if(i===count())e.appendChild(endCard());
  else loadInto(e,i,function(img){s.img=img;s.nw=img.naturalWidth||1;s.nh=img.naturalHeight||1;fit(s);if(!i||i===S.page)maybeStrip(s.nw,s.nh);});
  slides[i]=s;stage.appendChild(e);return s;
}
function fit(s){
  if(!s.img)return;
  var r=P.fit==='width'?W/s.nw:Math.min(W/s.nw,H/s.nh);
  if(P.fit==='width'&&W>H)r=Math.min(r,Math.max(H*0.95/s.nw,Math.min(W,900)/s.nw));
  s.w=s.nw*r;s.h=s.nh*r;s.k=1;s.img.style.width=s.w+'px';s.img.style.height=s.h+'px';
  s.x=(W-s.w)/2;if(P.mode==='rtl'&&s.w>W)s.x=W-s.w;
  s.y=s.h>H?0:(H-s.h)/2;paint(s);
}
function bounds(s){
  var w=s.w*s.k,h=s.h*s.k;
  return {x0:w>W?W-w:(W-w)/2,x1:w>W?0:(W-w)/2,y0:h>H?H-h:(H-h)/2,y1:h>H?0:(H-h)/2};
}
function settle(s){var b=bounds(s);s.x=clamp(s.x,b.x0,b.x1);s.y=clamp(s.y,b.y0,b.y1);}
function paint(s){if(s.img)s.img.style.transform='translate('+s.x+'px,'+s.y+'px) scale('+s.k+')';}
function place(){for(var k in slides){var s=slides[k];s.e.style.transform='translate3d('+((s.i-pos)*sign()*W)+'px,0,0)';}}
function around(){
  var i,k;
  for(i=S.page-1;i<=S.page+1;i++)slideAt(i);
  for(k in slides)if(Math.abs(slides[k].i-S.page)>1){dropImages(slides[k].e);stage.removeChild(slides[k].e);delete slides[k];}
  place();
}
function clearSlides(){for(var k in slides){dropImages(slides[k].e);stage.removeChild(slides[k].e);}slides={};}
function glide(to,then){
  cancelAnimationFrame(anim);var from=pos,t0=0,d=220;
  if(matchMedia('(prefers-reduced-motion:reduce)').matches){pos=to;place();then&&then();return;}
  function f(t){if(!t0)t0=t;var p=clamp((t-t0)/d,0,1);p=1-Math.pow(1-p,3);pos=from+(to-from)*p;place();if(p<1)anim=requestAnimationFrame(f);else then&&then();}
  anim=requestAnimationFrame(f);
}
function showPage(i,animate){
  i=clamp(i,0,count());
  if(vertical()){toItem(i);return;}
  var near=Math.abs(i-S.page)===1&&animate;
  S.page=i;
  if(near){slideAt(i);glide(i,around);}else{cancelAnimationFrame(anim);pos=i;around();}
  moved();
}
function turn(d){
  if(S.busy)return;
  if(vertical()){strip.scrollBy({top:d*H*0.85,behavior:'smooth'});return;}
  var t=S.page+d;
  if(t<0){if(S.ch>0)goChapter(S.ch-1,'end');return;}
  if(t>count()){if(S.ch<S.chapters.length-1)goChapter(S.ch+1,'start');return;}
  showPage(t,true);
}

/* gesti */
var g=null,lastTap=0,tapTimer=0,fling=0;
function pt(e,i){return {x:e.touches[i].clientX,y:e.touches[i].clientY};}
stage.addEventListener('touchstart',function(e){
  cancelAnimationFrame(fling);
  if(S.busy||e.target.tagName==='BUTTON')return;
  var s=slides[S.page];if(!s)return;
  if(e.touches.length===2){var a=pt(e,0),b=pt(e,1);g={pinch:true,moved:true,d:Math.hypot(a.x-b.x,a.y-b.y),k:s.k,s:s,cx:(a.x+b.x)/2,cy:(a.y+b.y)/2};
    if(pos!==S.page){pos=S.page;place();}return;}
  if(e.touches.length>1)return;
  cancelAnimationFrame(anim);
  var p=pt(e,0);g={x:p.x,y:p.y,lx:p.x,ly:p.y,t:Date.now(),s:s,axis:null,moved:false,vx:0,vy:0,lt:Date.now(),from:pos};
},{passive:true});
stage.addEventListener('touchmove',function(e){
  if(!g)return;e.preventDefault();var s=g.s,b;
  if(g.pinch){
    if(e.touches.length<2||!s.img)return;
    var a=pt(e,0),c=pt(e,1),d=Math.hypot(a.x-c.x,a.y-c.y),k=clamp(g.k*d/g.d,1,5),cx=(a.x+c.x)/2,cy=(a.y+c.y)/2;
    s.x=cx-(g.cx-s.x)*k/s.k;s.y=cy-(g.cy-s.y)*k/s.k;s.k=k;g.cx=cx;g.cy=cy;settle(s);paint(s);return;
  }
  var p=pt(e,0),dx=p.x-g.lx,dy=p.y-g.ly,now=Date.now(),dt=Math.max(1,now-g.lt);
  if(!g.moved){if(Math.hypot(p.x-g.x,p.y-g.y)<9)return;g.moved=true;
    b=bounds(s);var horiz=Math.abs(p.x-g.x)>Math.abs(p.y-g.y),mx=p.x-g.x;
    var room=mx>0?s.x<b.x1-1:s.x>b.x0+1;
    g.axis=(horiz&&!(s.img&&room))?'swipe':'pan';}
  g.vx=0.7*g.vx+0.3*dx/dt;g.vy=0.7*g.vy+0.3*dy/dt;g.lx=p.x;g.ly=p.y;g.lt=now;
  if(g.axis==='swipe'){
    var np=g.from-(p.x-g.x)*sign()/W;
    if(np<0)np=np*0.3;if(np>count())np=count()+(np-count())*0.3;
    pos=clamp(np,S.page-1,S.page+1);place();
  }else if(s.img){s.x+=dx;s.y+=dy;settle(s);paint(s);}
},{passive:false});
function finish(e){
  if(!g)return;var q=g,s=q.s;
  if(q.pinch){if(e.touches.length)return;g=null;if(s.k<1.05&&s.img){fit(s);}return;}
  g=null;
  if(!q.moved){if(e.type==='touchend')tap(q.x,q.y);if(pos!==S.page)glide(S.page);return;}
  if(q.axis==='swipe'){
    var off=(pos-S.page),v=-q.vx*sign(),dir=(off>0.22||v>0.35)?1:(off<-0.22||v<-0.35)?-1:0;
    if(dir&&off*dir>0){
      if(S.page+dir<0){glide(S.page);if(S.ch>0)goChapter(S.ch-1,'end');return;}
      if(S.page+dir>count()){glide(S.page);if(S.ch<S.chapters.length-1)goChapter(S.ch+1,'start');return;}
      showPage(S.page+dir,true);
    }else glide(S.page);
  }else if(s.img){
    var vx=q.vx*16,vy=q.vy*16;if(Date.now()-q.lt>80)return;
    var f=function(){vx*=0.94;vy*=0.94;s.x+=vx;s.y+=vy;settle(s);paint(s);if(Math.abs(vx)+Math.abs(vy)>0.4)fling=requestAnimationFrame(f);};f();
  }
}
stage.addEventListener('touchend',finish);stage.addEventListener('touchcancel',finish);
/* mouse e penna */
stage.addEventListener('click',function(e){if(e.sourceCapabilities&&e.sourceCapabilities.firesTouchEvents)return;if(Date.now()-lastTouch>700&&e.target.tagName!=='BUTTON')single(e.clientX);});
var lastTouch=0;addEventListener('touchend',function(){lastTouch=Date.now();},true);addEventListener('touchstart',function(){lastTouch=Date.now();body.classList.remove('keys');},true);
function tap(x,y){
  var now=Date.now();
  if(now-lastTap<280){lastTap=0;clearTimeout(tapTimer);zoomAt(x,y);return;}
  lastTap=now;clearTimeout(tapTimer);tapTimer=setTimeout(function(){lastTap=0;single(x);},290);
}
function single(x){
  if(!quiet()){bars(false);return;}
  if(vertical()||(x>W*0.3&&x<W*0.7)){bars(true);return;}
  turn((x<W/2?-1:1)*sign());
}
function zoomAt(x,y){
  if(vertical()){setZoom(zoom>1?1:1.8,x,y);return;}
  var s=slides[S.page];if(!s||!s.img)return;
  if(s.k>1.01){fit(s);return;}
  var k=Math.max(2.2,Math.min(4,H/s.h));s.x=x-(x-s.x)*k;s.y=y-(y-s.y)*k;s.k=k;settle(s);
  s.img.style.transition='transform .18s';paint(s);setTimeout(function(){if(s.img)s.img.style.transition='';},200);
}

/* ---------- lettura verticale ---------- */
var zoom=1,items=[],io=null,ticking=false,holdUntil=0;
function base(){return Math.min(W,820);}
function buildStrip(){
  dropImages(roll);roll.textContent='';items=[];if(io)io.disconnect();
  zoom=1;roll.style.width=base()+'px';
  io=new IntersectionObserver(function(l){l.forEach(function(x){var o=items[x.target.idx];if(!o)return;if(x.isIntersecting)fill(o);else empty(o);});},{root:strip,rootMargin:'250% 0px 250% 0px'});
  for(var i=0;i<count();i++){var e=el('div','item');e.idx=i;roll.appendChild(e);items.push({e:e,i:i,on:false,r:0});io.observe(e);}
  roll.appendChild(endCard());
}
function fill(o){
  if(o.on)return;o.on=true;o.e.textContent='';
  loadInto(o.e,o.i,function(img){o.r=img.naturalHeight/(img.naturalWidth||1);o.e.classList.add('sized');o.e.style.height='';if(Date.now()<holdUntil&&o.i<=S.page)toItem(S.page);});
}
function empty(o){if(!o.on)return;o.on=false;if(o.r)o.e.style.height=(o.r*roll.clientWidth)+'px';dropImages(o.e);o.e.textContent='';}
function toItem(i){
  holdUntil=Date.now()+2500;S.page=i;
  strip.scrollTop=i>=count()?roll.lastChild.offsetTop:items[i].e.offsetTop;moved();
}
function track(){
  ticking=false;if(!vertical()||S.busy||!items.length)return;
  var y=strip.scrollTop+H*0.5,lo=0,hi=items.length-1;
  while(lo<hi){var m=(lo+hi+1)>>1;if(items[m].e.offsetTop<=y)lo=m;else hi=m-1;}
  if(roll.lastChild.offsetTop<=y)lo=count();
  if(lo!==S.page){S.page=lo;moved();}
}
strip.addEventListener('scroll',function(){if(!ticking){ticking=true;requestAnimationFrame(track);}},{passive:true});
function setZoom(z,cx,cy){
  z=clamp(z,1,3);var r=roll.getBoundingClientRect(),fx=(cx-r.left)/r.width,fy=(cy-r.top)/r.height;
  zoom=z;roll.style.width=(base()*z)+'px';
  items.forEach(function(o){if(!o.on&&o.r)o.e.style.height=(o.r*base()*z)+'px';});
  var n=roll.getBoundingClientRect();strip.scrollLeft+=n.left+fx*n.width-cx;strip.scrollTop+=n.top+fy*n.height-cy;
}
var vp=null,vt=null;
strip.addEventListener('touchstart',function(e){
  holdUntil=0;
  if(e.touches.length===2){var a=pt(e,0),b=pt(e,1);vp={d:Math.hypot(a.x-b.x,a.y-b.y),z:zoom};vt=null;}
  else if(e.touches.length===1&&e.target.tagName!=='BUTTON'){var p=pt(e,0);vt={x:p.x,y:p.y,t:Date.now(),top:strip.scrollTop};}
},{passive:true});
strip.addEventListener('touchmove',function(e){
  if(vp&&e.touches.length===2){e.preventDefault();var a=pt(e,0),b=pt(e,1);setZoom(vp.z*Math.hypot(a.x-b.x,a.y-b.y)/vp.d,(a.x+b.x)/2,(a.y+b.y)/2);}
  else if(vt){var p=pt(e,0);if(Math.hypot(p.x-vt.x,p.y-vt.y)>9){vt=null;if(!quiet())bars(false);}}
},{passive:false});
strip.addEventListener('touchend',function(e){
  if(vp&&e.touches.length<2){vp=null;return;}
  if(vt&&Date.now()-vt.t<400&&Math.abs(strip.scrollTop-vt.top)<3)tap(vt.x,vt.y);vt=null;
});
strip.addEventListener('click',function(e){if(Date.now()-lastTouch>700&&e.target.tagName!=='BUTTON')single(e.clientX);});
function maybeStrip(w,h){if(!S.modeSet&&!vertical()&&h/w>2.6){S.modeSet=true;P.mode='v';apply();show();call('autoVertical');}}

/* ---------- barre ---------- */
/* un pannello che si sta aprendo diventa selezionabile solo dal fotogramma successivo */
function later(e){setTimeout(function(){e.focus();},50);}
function bars(on){body.classList.toggle('quiet',!on);if(on&&body.classList.contains('keys'))later(edge);else if(!on&&document.activeElement)document.activeElement.blur();}
function buildEdge(){
  edge.textContent='';edge.className=count()>140?'many dense':count()>70?'many':'';
  for(var i=0;i<count();i++)edge.appendChild(el('i'));
}
function mark(p){
  var l=edge.children,c=Math.min(p,count()-1);
  for(var i=0;i<l.length;i++)l[i].className=i===c?'now':(i<c?'on':'')+(Math.abs(i-c)===1?' near':'');
  var o=byId('count');o.textContent='Pagina ';o.appendChild(el('b',null,c+1));o.appendChild(document.createTextNode(' di '+count()));
  edge.setAttribute('aria-valuemin',1);edge.setAttribute('aria-valuemax',count());edge.setAttribute('aria-valuenow',c+1);
}
var saveTimer=0;
function moved(){
  var c=Math.min(S.page,count()-1),ch=S.chapters[S.ch];
  byId('num').textContent=S.page>=count()?'':(c+1)+' / '+count();
  mark(S.page);
  /* tornando indietro si entra dall'ultima pagina del capitolo precedente: non vuol dire averlo finito */
  if(S.page!==count()-1)S.back=false;
  var a=S.ch,done=S.page>=count()-1&&!S.back;
  if(done)ch.s=2;else if(ch.s!==2)ch.s=1;
  ch.p=c;
  clearTimeout(saveTimer);
  /* la fine si salva subito: chiudendo o cambiando capitolo il ritardo la farebbe perdere */
  if(done)call('page',a,c,true);else saveTimer=setTimeout(function(){call('page',a,c,false);},200);
  call('near',c);
  if(count()-S.page<=4&&S.ch<S.chapters.length-1)call('prefetch',S.ch+1);
}
function at(e){var r=edge.getBoundingClientRect(),f=clamp((e.clientX-r.left)/r.width,0,0.9999);if(P.mode==='rtl')f=0.9999-f;return Math.floor(f*count());}
var drag=false;
edge.addEventListener('pointerdown',function(e){if(S.busy||!count())return;drag=true;try{edge.setPointerCapture(e.pointerId);}catch(x){}mark(at(e));});
edge.addEventListener('pointermove',function(e){if(drag)mark(at(e));});
edge.addEventListener('pointerup',function(e){if(!drag)return;drag=false;showPage(at(e),false);});
edge.addEventListener('pointercancel',function(){drag=false;mark(S.page);});
byId('close').onclick=function(){call('close');};
byId('chL').onclick=function(){goChapter(S.ch-sign(),'resume');};
byId('chR').onclick=function(){goChapter(S.ch+sign(),'resume');};

/* ---------- pannelli ---------- */
var sheet=null;
function openSheet(id){
  sheet=byId(id);sheet.classList.add('open');byId('shade').classList.add('open');
  var f=sheet.querySelector('.cur')||sheet.querySelector('.on')||sheet.querySelector('button');
  if(id==='list'&&f){var b=sheet.querySelector('.scroll');b.scrollTop=f.offsetTop-b.offsetTop-b.clientHeight*0.4;}
  if(f&&body.classList.contains('keys'))later(f);
}
function closeSheet(){if(!sheet)return false;sheet.classList.remove('open');byId('shade').classList.remove('open');sheet=null;if(body.classList.contains('keys'))byId('bList').focus();return true;}
byId('shade').onclick=closeSheet;
byId('bList').onclick=function(){
  var box=byId('list').querySelector('.scroll');box.textContent='';
  S.chapters.forEach(function(c,i){
    var r=el('button','row'+(i===S.ch?' cur':'')+(c.s===2?' done':''));r.appendChild(el('span',null,c.t));
    var m=el('em');if(i===S.ch)m.textContent='In lettura';else if(c.s===2){m.innerHTML='<svg viewBox="0 0 24 24" aria-label="Letto"><path d="M5 12.5l4.5 4.5L19 7.5"/></svg>';}else if(c.s===1&&c.p>0)m.textContent='Pagina '+(c.p+1);
    r.appendChild(m);r.onclick=function(){closeSheet();if(i!==S.ch)goChapter(i,'resume');};box.appendChild(r);
  });
  openSheet('list');
};
byId('bOpts').onclick=function(){syncOpts();openSheet('opts');};
function syncOpts(){
  [].forEach.call(document.querySelectorAll('.seg'),function(s){[].forEach.call(s.children,function(b){var on=P[s.getAttribute('data-k')]===b.getAttribute('data-v');b.classList.toggle('on',on);b.setAttribute('aria-pressed',on);});});
  byId('oFit').classList.toggle('hide',vertical());byId('light').value=P.light;
}
[].forEach.call(document.querySelectorAll('.seg button'),function(b){b.onclick=function(){
  var k=b.parentNode.getAttribute('data-k'),v=b.getAttribute('data-v');if(P[k]===v)return;
  P[k]=v;call('pref',k,v);if(k==='mode')S.modeSet=true;apply();if(k==='mode')show();if(k==='fit')for(var i in slides)fit(slides[i]);syncOpts();
};});
byId('light').oninput=function(){P.light=+this.value;apply();};
byId('light').onchange=function(){call('pref','light',String(P.light));};
function apply(){
  var c={black:['#000','#fff'],gray:['#26282b','#fff'],white:['#fff','#111']}[P.bg]||['#000','#fff'],r=document.documentElement.style;
  r.setProperty('--page',c[0]);r.setProperty('--ink',c[1]);
  byId('dim').style.opacity=(100-P.light)/100;byId('num').classList.toggle('hide',P.number==='off');
  body.classList.toggle('rtl',P.mode==='rtl');
  stage.classList.toggle('hide',vertical());strip.classList.toggle('hide',!vertical());
  nav();
}
function nav(){
  function set(b,d){var i=S.ch+d,ok=i>=0&&i<S.chapters.length;b.disabled=!ok;b.setAttribute('aria-label',(d<0?'Capitolo precedente':'Capitolo successivo'));}
  set(byId('chL'),-sign());set(byId('chR'),sign());
}

/* ---------- capitoli ---------- */
function show(){
  if(!count())return;var p=S.page;cancelAnimationFrame(anim);cancelAnimationFrame(fling);
  if(vertical()){clearSlides();buildStrip();toItem(p);}
  else{if(io)io.disconnect();dropImages(roll);roll.textContent='';items=[];pos=S.page=p;clearSlides();around();moved();}
}
function cover(text,retry){
  veil.classList.remove('hide');veil.querySelector('.ring').classList.toggle('hide',!!retry);
  veil.querySelector('p').textContent=text;var b=veil.querySelector('.cta');b.classList.toggle('hide',!retry);b.onclick=retry||null;
  if(retry&&body.classList.contains('keys'))b.focus();
}
function goChapter(i,where){
  if(S.busy||i<0||i>=S.chapters.length)return;
  S.busy=true;S.want={i:i,where:where};clearTimeout(tapTimer);cover(S.chapters[i].t,null);call('chapter',i);
}
window.Reader={
  init:function(o){
    S.title=o.title;S.chapters=o.chapters;S.modeSet=!!o.modeSet;for(var k in o.prefs)P[k]=o.prefs[k];
    var r=document.documentElement.style;for(k in o.colors)r.setProperty('--'+k,o.colors[k]);
    byId('book').textContent=o.title;apply();
  },
  open:function(o){
    var w=S.want&&S.want.i===o.index?S.want.where:'resume';
    S.busy=false;S.want=null;S.ch=o.index;S.pages=o.pages;S.back=w==='end';
    S.page=w==='end'?o.pages.length-1:w==='start'?0:clamp(o.saved||0,0,o.pages.length-1);
    if(w==='resume'&&S.page===o.pages.length-1&&S.chapters[S.ch].s===2)S.page=0;
    byId('chap').textContent=S.chapters[S.ch].t;veil.classList.add('hide');buildEdge();apply();show();
  },
  fail:function(o){S.busy=false;var i=o.index;cover(o.message,function(){goChapter(i,(S.want&&S.want.where)||'resume');});if(quiet())bars(true);},
  blocked:function(m){cover(m,function(){veil.classList.add('hide');call('retry','');show();});},
  insets:function(t,r,b,l){var s=document.documentElement.style;s.setProperty('--it',t+'px');s.setProperty('--ir',r+'px');s.setProperty('--ib',b+'px');s.setProperty('--il',l+'px');},
  back:function(){if(closeSheet())return true;if(!quiet()&&count()){bars(false);return body.classList.contains('keys');}return false;},
  key:key
};
/* ---------- telecomando ---------- */
function focusables(){
  var root=sheet||(veil.classList.contains('hide')?null:veil),l;
  l=root?root.querySelectorAll('button,input'):document.querySelectorAll('.bar button,#edge');
  return [].filter.call(l,function(e){return !e.disabled&&e.offsetParent!==null&&e.offsetWidth>0;});
}
function key(k){
  body.classList.add('keys');
  var open=sheet||!veil.classList.contains('hide'),a=document.activeElement;
  if(!open&&quiet()){
    if(k==='enter'){
      var act=vertical()?null:slides[S.page].e.querySelector('button');if(act){act.click();return;}
      bars(true);return;}
    if(vertical()){if(k==='up'||k==='down')turn(k==='up'?-1:1);else bars(true);return;}
    var s=slides[S.page];
    if(k==='left')turn(-sign());else if(k==='right')turn(sign());
    else if(s&&s.img&&s.h*s.k>H){s.y+=(k==='up'?1:-1)*H*0.6;settle(s);paint(s);}else bars(true);
    return;
  }
  if(a===edge&&(k==='left'||k==='right')){showPage(clamp(Math.min(S.page,count()-1)+(k==='right'?1:-1)*sign(),0,count()-1),false);return;}
  if(a&&a.type==='range'&&(k==='left'||k==='right')){a.value=+a.value+(k==='right'?5:-5);a.oninput();a.onchange();return;}
  if(k==='enter'){if(a===edge)bars(false);else if(a&&a.click&&a!==body)a.click();return;}
  var l=focusables();if(!l.length)return;if(l.indexOf(a)<0){l[0].focus();return;}
  var r=a.getBoundingClientRect(),cx=r.left+r.width/2,cy=r.top+r.height/2,best=null,bd=1e9;
  l.forEach(function(e){if(e===a)return;var q=e.getBoundingClientRect(),dx=q.left+q.width/2-cx,dy=q.top+q.height/2-cy,
    m=k==='left'?-dx:k==='right'?dx:k==='up'?-dy:dy,c=(k==='left'||k==='right')?Math.abs(dy):Math.abs(dx);
    if(m<4||((k==='left'||k==='right')&&c>m))return;var d=m+c*(k==='up'||k==='down'?0.15:2);if(d<bd){bd=d;best=e;}});
  if(best){best.focus();best.scrollIntoView({block:'nearest'});}
}
addEventListener('keydown',function(e){var m={ArrowLeft:'left',ArrowRight:'right',ArrowUp:'up',ArrowDown:'down',Enter:'enter'}[e.key];if(m){e.preventDefault();key(m);}});
addEventListener('resize',function(){
  if(innerWidth===W&&innerHeight===H)return;W=innerWidth;H=innerHeight;if(!count())return;
  if(vertical()){var p=S.page;roll.style.width=base()*zoom+'px';items.forEach(function(o){if(!o.on&&o.r)o.e.style.height=(o.r*base()*zoom)+'px';});toItem(p);}
  else{for(var k in slides)fit(slides[k]);pos=S.page;place();}
});
addEventListener('contextmenu',function(e){e.preventDefault();});
apply();call('ready');
})();
</script></body></html>"""
}
