(function(){
var R=matchMedia("(prefers-reduced-motion:reduce)").matches;
/* 1. living waveform behind the wordmark: three sine lines that lean toward the pointer */
var cv=document.getElementById("wave");
if(cv){var cx=cv.getContext("2d"),W=0,H=0,dpr=Math.min(devicePixelRatio||1,2),mx=.5,vis=true,t0=performance.now();
function size(){var r=cv.getBoundingClientRect();W=r.width;H=r.height;cv.width=W*dpr;cv.height=H*dpr;cx.setTransform(dpr,0,0,dpr,0,0)}
size();addEventListener("resize",size);
addEventListener("pointermove",function(e){mx=e.clientX/innerWidth},{passive:true});
new IntersectionObserver(function(e){vis=e[0].isIntersecting}).observe(cv);
function draw(now){requestAnimationFrame(draw);if(!vis||document.hidden)return;var t=R?0:(now-t0)/1000;cx.clearRect(0,0,W,H);
for(var k=0;k<3;k++){cx.beginPath();var a=(34-k*9),f=.0085+k*.003,ph=t*(.8+k*.35)+k*1.7;
for(var x=0;x<=W;x+=4){var env=Math.exp(-Math.pow((x/W-mx)*2.2,2))*.9+.35;var y=H/2+Math.sin(x*f+ph)*a*env+Math.sin(x*f*2.3-ph*1.4)*a*.25*env;x?cx.lineTo(x,y):cx.moveTo(x,y)}
cx.strokeStyle="rgba(236,230,214,"+(.5-k*.15)+")";cx.lineWidth=1.4-k*.3;cx.stroke()}}
requestAnimationFrame(draw)}
/* 2. quote text reads in word by word as it crosses the screen */
var qs=[].slice.call(document.querySelectorAll(".overture__quote-card .serif-quote"));
qs.forEach(function(q){var out=[];(function walk(n){[].slice.call(n.childNodes).forEach(function(c){if(c.nodeType==3){var f=document.createDocumentFragment();c.textContent.split(/(\s+)/).forEach(function(p){if(!p)return;if(/^\s+$/.test(p)){f.appendChild(document.createTextNode(p))}else{var s=document.createElement("span");s.className="w";s.textContent=p;f.appendChild(s);out.push(s)}});c.parentNode.replaceChild(f,c)}else if(c.nodeType==1)walk(c)})})(q);q._w=out});
function words(){if(R)return;qs.forEach(function(q){var r=q.getBoundingClientRect(),p=1-(r.top-innerHeight*.28)/(innerHeight*.5);p=Math.max(0,Math.min(1,p));var n=q._w.length;q._w.forEach(function(s,i){var v=Math.max(0,Math.min(1,p*(n+4)/n*1.0-i/n*.9));s.style.setProperty("--o",(.28+.72*v).toFixed(2))})})}
/* 3. statement band slides with scroll, numbers count up once */
var tr=document.querySelector(".statement__track"),st=document.querySelector(".statement");
function slide(){if(!tr||R)return;var r=st.getBoundingClientRect(),p=Math.max(0,Math.min(1,(innerHeight-r.top)/(innerHeight+r.height)));tr.style.transform="translate3d("+(-p*34).toFixed(2)+"%,0,0)"}
var counted=false;function count(){if(counted||!st)return;var r=st.getBoundingClientRect();if(r.top>innerHeight*.8)return;counted=true;[].slice.call(document.querySelectorAll("[data-count]")).forEach(function(el){var to=+el.dataset.count,suf=el.dataset.suf||"",t0=performance.now();(function s(n){var p=Math.min(1,(n-t0)/1400),e=1-Math.pow(1-p,4);el.textContent=Math.round(to*e)+suf;if(p<1)requestAnimationFrame(s)})(t0)})}
/* 4. magnetic primary buttons */
if(!R&&matchMedia("(hover:hover)").matches)[].slice.call(document.querySelectorAll(".chip--ink,.gnav__cta")).forEach(function(b){b.addEventListener("pointermove",function(e){var r=b.getBoundingClientRect();b.style.transform="translate("+((e.clientX-r.left-r.width/2)*.18).toFixed(1)+"px,"+((e.clientY-r.top-r.height/2)*.28).toFixed(1)+"px)"});b.addEventListener("pointerleave",function(){b.style.transform=""})});
var tk=false;function on(){if(tk)return;tk=true;requestAnimationFrame(function(){tk=false;words();slide();count()})}
addEventListener("scroll",on,{passive:true});addEventListener("resize",on);on();
})();
