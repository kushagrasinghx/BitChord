/* wavr lyrics demo: a port of the word-synced lyric motion (line focus, left-to-right sweep, word lift, long-word bloom, eased scroll).
   Lyrics: short excerpt, owned by their writers. */
(function(){
var RAW=[[1500,"Smile on my face, I'll slime you"],[6400,"I just pulled down a Porsche, yeah, it's slime blue"],[11900,"And it got green guts, I'll remind you"],[16600,"I got my diamonds from Alex, it's gonna blind you"]];
var DUR=25000;
function build(){var L=[];RAW.forEach(function(r,i){var ws=r[1].split(" "),t=r[0],next=RAW[i+1]?RAW[i+1][0]:DUR,endLine=i==RAW.length-1?22400:next-690,words=[],tot=0;
 ws.forEach(function(w){tot+=220+55*w.length});
 var avail=endLine-t-40*(ws.length-1),last=ws.length-1,fixed=0,nonlast=ws.slice(0,last).reduce(function(a,w){return a+220+55*w.length},0);
 var scale=Math.min(1,(avail-700)/nonlast);
 ws.forEach(function(w,k){var d=(220+55*w.length)*scale,s=t;if(k>0){s=words[k-1].e+40}
  var e=k==last?endLine:s+d;words.push({text:w,s:s,e:e})});
 L.push({t:t,words:words,end:words[last].e})});return L}
function clamp(v,a,b){return v<a?a:v>b?b:v}function sm(t){return t*t*(3-2*t)}
function bez(t){if(t<=0)return 0;if(t>=1)return 1;var x1=.41,y1=0,x2=.12,y2=.99,lo=0,hi=1,u=t;for(var i=0;i<24;i++){u=(lo+hi)/2;var x=3*(1-u)*(1-u)*u*x1+3*(1-u)*u*u*x2+u*u*u;x<t?lo=u:hi=u}return 3*(1-u)*(1-u)*u*y1+3*(1-u)*u*u*y2+u*u*u}
var ALPHA=[1,.8,.7,.58,.46],BL=[0,1,1,1.7,2.4];
function mount(root,opts){opts=opts||{};var L=build(),ctn=root.querySelector(".lc"),lines=[];
 L.forEach(function(l){var d=document.createElement("div");d.className="lr";var inner=document.createElement("div");inner.className="li";
  var base=document.createElement("div"),lit=document.createElement("div");base.className="lb";lit.className="ll";
  l.bw=[];l.lw=[];l.words.forEach(function(w,k){[[base,l.bw],[lit,l.lw]].forEach(function(p){var s=document.createElement("span");s.className="lw";s.textContent=w.text;p[0].appendChild(s);if(k<l.words.length-1)p[0].appendChild(document.createTextNode(" "));p[1].push(s)})});
  inner.appendChild(base);inner.appendChild(lit);d.appendChild(inner);ctn.appendChild(d);l.el=d;l.inner=inner;lines.push(l)});
 var tops=[],geo=[];function measure(){lines.forEach(function(l,i){tops[i]=l.el.offsetTop;geo[i]=l.lw.map(function(s){return{left:s.offsetLeft,width:s.offsetWidth}})})}
 measure();if(document.fonts&&document.fonts.ready)document.fonts.ready.then(measure);addEventListener("resize",measure);
 var R=matchMedia("(prefers-reduced-motion:reduce)").matches,scroll={cur:0,from:0,delta:0,start:-1,dur:400,tgt:-1,t0:0};
 function gap(i){var n=L[i+1];return n?clamp(n.t-L[i].end,350,500):350}
 function activeAt(t){var a=-1;for(var i=0;i<L.length;i++)if(L[i].t<=t)a=i;return a}
 function render(t,now){
  var a=activeAt(t),look=activeAt(t+(a>=0?gap(a):350)),tg=look<0?0:look;
  if(tg!==scroll.tgt){var to=(tops[tg]||0)-30;if(scroll.tgt>=0&&now!==undefined&&!opts.frame){scroll.from=scroll.cur;scroll.delta=to-scroll.cur;scroll.start=now;scroll.dur=gap(Math.max(a,0))}else{scroll.cur=to;scroll.start=-1;scroll.delta=0}scroll.tgt=tg;scroll.to=to}
  var el=0;if(opts.frame){/* deterministic: derive from t only */var dd=scroll.to;}
  var prog=1;if(scroll.start>=0){el=now-scroll.start;prog=bez(el/scroll.dur);scroll.cur=scroll.from+scroll.delta*prog;if(el>scroll.dur*1.2)scroll.start=-1}
  ctn.style.transform="translate3d(0,"+(-scroll.cur).toFixed(2)+"px,0)";
  var d=a<0?-1:a;
  lines.forEach(function(l,i){var isA=i===d,h=d<0?0:i-d,u=Math.min(Math.abs(h),4),alpha=isA?1:ALPHA[u],blur=isA?0:(BL[u]>0?.57735*BL[u]+.5:0),sc=isA?1:.98,dim=h<0?1:.45;
   l.el.style.opacity=alpha;l.el.style.filter=blur>0?"blur("+blur.toFixed(2)+"px)":"none";l.inner.style.transform="scale("+sc+")";l.el.firstChild.style.setProperty("--dim",dim);
   var off=0;if(scroll.start>=0&&scroll.start>=0){var lag=.06*Math.min(Math.max(scroll.delta>=0?i-scroll.tgt:scroll.tgt-i,0),3)*scroll.dur;if(lag>0){off=scroll.delta*(bez(el/scroll.dur)-bez((el-lag)/scroll.dur))}}
   l.el.style.transform=off?"translate3d(0,"+off.toFixed(2)+"px,0)":"";
   l.words.forEach(function(w,k){var lw=l.lw[k],bw=l.bw[k],p=t<w.s?0:t>=w.e?1:(t-w.s)/Math.max(w.e-w.s,1);
    if(h<0)p=1;if(h>0)p=0;
    var lift=0,bloom=0;if(isA&&!R){var dn=clamp(w.e-w.s,250,700),r1=clamp((t-w.s)/dn,0,1),r2=clamp(1-(t-w.e)/700,0,1);lift=(.25+.75*sm(clamp((w.e-w.s-150)/750,0,1)))*sm(Math.min(r1,r2));
      var len=w.e-w.s;if(len>900&&t>=w.s){var rr=clamp((t-w.s)/(1.5*len),0,1);bloom=rr<.25?sm(rr/.25):rr<.3?1:rr<.75?1-sm((rr-.3)/.45):0;bloom*=Math.min(1,(len-700)/1500)}}
    var tr=lift>.01?"translateY("+(-2*lift).toFixed(2)+"px)":"";bw.style.transform=tr;
    var sc2=1+.05*bloom;lw.style.transform=(tr?tr+" ":"")+(bloom>.01?"scale("+sc2.toFixed(3)+")":"");lw.style.textShadow=bloom>.02?"0 0 "+(18*bloom).toFixed(1)+"px rgba(255,255,255,"+(.7*bloom).toFixed(2)+")":"none";
    var g=geo[i][k];if(!g)return;if(p<=0){lw.style.opacity=0;lw.style.webkitMaskImage=lw.style.maskImage="none"}else if(p>=1){lw.style.opacity=1;lw.style.webkitMaskImage=lw.style.maskImage="none"}else{lw.style.opacity=1;var x=g.width*p,m="linear-gradient(to right,#000 "+Math.max(x-30,0)+"px,transparent "+x+"px)";lw.style.webkitMaskImage=lw.style.maskImage=m}})})}
 if(opts.frame){window.__renderAt=function(t){scroll.start=-1;scroll.tgt=-1;render(t);return 1}}
 if(R){render(3000);return}
 var t0=performance.now(),vis=true,raf=0;function loop(now){if(!vis)return;var t=(now-t0)%DUR;if(t<(loop.last||0)){scroll.tgt=-1}loop.last=t;render(t,now);raf=requestAnimationFrame(loop)}
 new IntersectionObserver(function(es){var v=es[0].isIntersecting;if(v&&!vis){vis=true;t0=performance.now()-(loop.last||0);raf=requestAnimationFrame(loop)}else if(!v){vis=false;cancelAnimationFrame(raf)}},{threshold:.15}).observe(root);
 if(!opts.frame)raf=requestAnimationFrame(loop)}
window.WavrLyrics={mount:mount,DUR:DUR};
})();
