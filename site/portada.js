/* Home page of ridescreen.app (all languages). The texts come from the page itself: docs/web-home. */
(function(){
"use strict";
var BASE=document.currentScript.src.replace(/portada\.js.*$/,""),TXT=JSON.parse(document.getElementById("textos").textContent);
var $=function(s,r){return(r||document).querySelector(s)},$$=function(s,r){return[].slice.call((r||document).querySelectorAll(s))};
var raiz=document.documentElement,quieto={matches:matchMedia("(prefers-reduced-motion:reduce)").matches&&!/[?&]anima=1/.test(location.search)}; /* ?anima=1: ver el movimiento en un PC con las animaciones desactivadas */

/* imagen (rótulos en inglés en todos los idiomas), nombres, [fondo, tinta] de día, [fondo, tinta] de noche */
var D=[
 ["costa-sunset-mapa",{"es":"Costa Sunset · Mapa","ca":"Costa Sunset · Mapa","en":"Costa Sunset · Map"},["#4FC0EE","#0B2233"],["#25103D","#FF8F6B"]],
 ["cartel-en",{"es":"Cartel","ca":"Cartell","en":"Poster"},["#FF4326","#14110F"],["#1A0D0A","#FF5A3C"]],
 ["mundo-bloques-en",{"es":"Mundo de Bloques","ca":"Món de Blocs","en":"Block World"},["#9BD14B","#17260A"],["#0C1230","#8BE04A"]],
 ["carbono-gt-en",{"es":"Carbono GT","ca":"Carboni GT","en":"Carbon GT"},["#DFE2E6","#17191B"],["#111315","#FF5566"]],
 ["salidas-en",{"es":"Salidas","ca":"Sortides","en":"Departures"},["#F4C21F","#15130C"],["#16130A","#F4C21F"]],
 ["neon-en",{"es":"Neón","ca":"Neó","en":"Neon"},["#FF4FA3","#22061A"],["#220A20","#FF6DB6"]],
 ["carguero-en",{"es":"Carguero","ca":"Carguer","en":"Freighter"},["#62CF8E","#0C2114"],["#0E150D","#7DF5AE"]],
 ["linea-en",{"es":"Línea","ca":"Línia","en":"Line"},["#C9D4F2","#1B2438"],["#070D22","#8FB0FF"]],
 ["vinilo-en",{"es":"Vinilo","ca":"Vinil","en":"Vinyl"},["#E9DCC3","#2E1B0E"],["#20140B","#F9914A"]],
 ["fluorescente-en",{"es":"Fluorescente","ca":"Fluorescent","en":"Fluorescent"},["#A9BFA6","#0F1C16"],["#05130F","#3BE3CF"]],
 ["nixie-en",{"es":"Nixie","ca":"Nixie","en":"Nixie"},["#DDAE70","#24140A"],["#160B05","#FF9238"]]
];
var L=raiz.lang;D.forEach(function(d){d[1]=d[1][L]||(L!=="ca"&&d[1].en)||d[1].es}); /* nombre en el idioma de la página, como en la galería */
var i=0,ocupado=false,espera=null,auto=true,hasta=0;
var escena=$("#escena"),cara=$("#cara"),fichas=$("#fichas");
function ruta(n,m){return BASE+"img/hero/"+D[n][0]+"-"+m+".webp"}
function modo(){return raiz.dataset.modo}

D.forEach(function(d,n){
 var b=document.createElement("button");b.type="button";b.setAttribute("aria-label",d[1]);b.title=d[1];
 b.innerHTML='<i style="--a:'+d[2][0]+';--b:'+d[3][1]+'"></i>';
 b.addEventListener("click",function(){toca();cambia(n,modo())});fichas.appendChild(b);
});

function pinta(n,m){
 var c=D[n][m==="dia"?2:3];
 raiz.dataset.modo=m;
 raiz.style.setProperty("--flood",c[0]);raiz.style.setProperty("--ink",c[1]);raiz.style.setProperty("--glow",D[n][3][1]);
 raiz.style.backgroundColor=document.body.style.backgroundColor=c[0];
 cara.src=ruta(n,m);cara.alt=(m==="dia"?TXT.dash_alt_day:TXT.dash_alt_night).replace("{name}",D[n][1]);
 $("#nombre").textContent=D[n][1];
 $$("button",fichas).forEach(function(b,k){b.setAttribute("aria-pressed",k===n)});
 $$("#modo button").forEach(function(b){b.setAttribute("aria-pressed",b.dataset.m===m)});
 i=n;
}

/* Barrido: lento, rápido, suave (curva medida en el diseño de referencia) */
var T=[0,.134,.278,.412,.485,.546,.583,.62,.69,.79,.93,1],C=[0,.012,.047,.105,.158,.246,.55,.825,.9,.94,.975,1];
function cubre(t){for(var k=1;k<T.length;k++)if(t<=T[k]){var u=(t-T[k-1])/(T[k]-T[k-1]);u=u*u*(3-2*u);return C[k-1]+(C[k]-C[k-1])*u}return 1}

/* La escena real cambia al instante; encima queda una copia de la anterior que se va descubriendo. */
function cambia(n,m){
 n=(n+D.length)%D.length;
 if(ocupado){espera=[n,m];return} /* un toque durante el cambio se atiende al acabar */
 if(n===i&&m===modo())return;
 ocupado=true;
 var img=new Image();img.src=ruta(n,m);
 (img.decode?img.decode():Promise.resolve()).catch(function(){}).then(function(){
  escena.classList.remove("entra");
  var f=escena.cloneNode(true),viejo=getComputedStyle(raiz),vertical=m!==modo(),atras=!vertical&&n<i&&!(i===D.length-1&&n===0);
  ["--flood","--ink","--glow"].forEach(function(v){f.style.setProperty(v,viejo.getPropertyValue(v))});
  f.removeAttribute("id");$$("[id]",f).forEach(function(e){e.removeAttribute("id")});
  f.classList.add("fantasma");f.setAttribute("aria-hidden","true");f.inert=true;
  $("#hero").appendChild(f);pinta(n,m);
  var t0=performance.now(),dur=970;
  (function paso(t){
   var c=cubre(Math.max(0,Math.min(1,(t-t0)/dur)))*100;
   if(quieto.matches)f.style.opacity=1-Math.max(0,Math.min(1,(t-t0)/dur)); /* animaciones desactivadas en el sistema: fundido, nada se desplaza */
   else f.style.clipPath=vertical?"inset("+c+"% 0 0 0)":atras?"inset(0 0 0 "+c+"%)":"inset(0 "+c+"% 0 0)";
   if(t-t0<dur)requestAnimationFrame(paso);
   else{f.remove();ocupado=false;var e=espera;espera=null;if(e)cambia(e[0],e[1]);new Image().src=ruta((i+1)%D.length,modo())}
  })(t0);
 });
}
function toca(){hasta=Date.now()+9000}
$(".nombre",escena).addEventListener("click",function(){toca();cambia(i+1,modo())});
var ini=/[?&]d=(\d+)/.exec(location.search);
pinta(ini?+ini[1]%D.length:0,modo());
$$("#modo button").forEach(function(b){b.addEventListener("click",function(){toca();cambia(i,b.dataset.m)})});

var pausa=$("#pausa");
function dibujaPausa(){
 pausa.setAttribute("aria-label",auto?TXT.pause:TXT.resume);
 $("path",pausa).setAttribute("d",auto?"M5 3h3.5v14H5zM11.5 3H15v14h-3.5z":"M5 2.5l12 7.5-12 7.5z");
}
pausa.addEventListener("click",function(){auto=!auto;hasta=0;dibujaPausa()});dibujaPausa();
var alaVista=true;
if("IntersectionObserver"in window)new IntersectionObserver(function(e){alaVista=e[e.length-1].intersectionRatio>.45},{threshold:[0,.45,.5]}).observe(escena);
setInterval(function(){if(auto&&!ocupado&&alaVista&&!document.hidden&&Date.now()>hasta&&!$(".idioma[open]"))cambia(i+1,modo())},4200);

var x0=null,y0=0,bisel=$(".bisel",escena);
bisel.addEventListener("pointerdown",function(e){x0=e.clientX;y0=e.clientY});
bisel.addEventListener("dragstart",function(e){e.preventDefault()});
addEventListener("pointerup",function(e){
 if(x0===null)return;var dx=e.clientX-x0,dy=e.clientY-y0;x0=null;
 if(Math.abs(dx)>45&&Math.abs(dx)>Math.abs(dy)){toca();cambia(i+(dx<0?1:-1),modo())}
});

/* En un iPhone, la App Store va primero */
if(/iPhone|iPad|iPod/.test(navigator.userAgent)){
 var c=$("#cta"),a=$("[data-ios]",c),g=$("[data-apk]",c);
 c.insertBefore(a,g);
}

/* Muro de diseños */
var M={"berlinetta":"Berlinetta","vitral":"Vitral","cronografo":"Cronógrafo","tinta":"Tinta","vatios":"Vatios","cinta":"Cinta","salidas":"Salidas","lupa":"Lupa","orbita":"Órbita","cabina":"Cabina","carbono-gt":"Carbono GT","carguero":"Carguero","rally-raid":"Rally Raid","caza-1940":"Caza 1940","neon":"Neón","pulso":"Pulso","nixie":"Nixie","ciudad":"Ciudad","linea":"Línea","magma":"Magma","cartel":"Cartel","vinilo":"Vinilo","superbike-90":"Superbike 90","fluorescente":"Fluorescente"};
$("#muro").innerHTML=Object.keys(M).map(function(k){
 return'<a href="'+BASE+'dashpacks/" title="'+M[k]+'"><img src="'+BASE+'img/muro/'+k+'.webp" width="560" height="292" loading="lazy" alt="'+TXT.design_alt.replace("{name}",M[k])+'"></a>';
}).join("");

/* Compatibilidad: solo lo que ya dice la web actual */
var B=[
 ["Zontes 125X",TXT.bike_125x],["Zontes 125M"],["Zontes 125V"],["Zontes 125D"],["Zontes 125E",TXT.bike_900],["Zontes 150X"],["Zontes 150V"],
 ["Zontes 350D",TXT.bike_350],["Zontes 350E",TXT.bike_350],["Zontes 350M",TXT.bike_both],["Zontes T350",TXT.bike_ios1],["Zontes T350X",TXT.bike_t350x],["Zontes 350 T2",TXT.bike_and],
 ["Zontes 368G",TXT.bike_368g],["Zontes 368K"],["Zontes 368E"],["Zontes 368M",TXT.bike_368m],["Zontes 703F",TXT.bike_900],["Zontes 703R",TXT.bike_ios1],["Zontes 703T"],["Zontes 703RR",TXT.bike_900],
 ["Voge 800"],["Voge 900 DSX",TXT.bike_both],["Voge SR450X",TXT.bike_both],["Voge"],["CFMoto"],["CFMOTO 675SR-R",TXT.bike_ios1],["Moto Morini"],["QJ Motor",TXT.bike_qj],["QJ Motor ATR 125",TXT.bike_900],["QJ Motor SRK 800 RR",TXT.bike_qj1],["QJ Motor SRK 921",TXT.bike_qj1],["QJ Motor MTX 125",TXT.bike_qj1],["QJ Motor Fort 4.2",TXT.bike_qj1],["QJ Motor SRT 300 DX",TXT.bike_ios1],["QJ Motor SRT 450 RX",TXT.bike_ios1],["QJ Motor MTX 300",TXT.bike_ios1],["Benelli TRK 702",TXT.bike_trk702],["Benelli"],["Morbidelli"],["Rieju"],["GPX DZ2",TXT.bike_gpx],["GPX DZ3 Plus",TXT.bike_dz3],["RKS RZ 250 S",TXT.bike_ios1]
];
var ul=$("#lista"),q=$("#q"),dice=$("#dice"),GEN=TXT.bike_generic;
function llano(s){return s.toLowerCase().replace(/[^a-z0-9]/g,"")}
B.forEach(function(b){var l=document.createElement("li");l.textContent=b[0];ul.appendChild(l)});
function busca(){
 var t=llano(q.value),r=[];
 $$("li",ul).forEach(function(l,n){var s=!!t&&llano(B[n][0]).indexOf(t)>-1;l.classList.toggle("si",s);if(s)r.push(B[n])});
 /* "703R" is also inside "703RR": the exact name, or the only one that ends like that, wins */
 if(r.length>1){var x=r.filter(function(b){return llano(b[0])===t});if(!x.length&&t.length>3)x=r.filter(function(b){return llano(b[0]).slice(-t.length)===t});if(x.length===1)r=x}
 ul.classList.toggle("filtra",!!t);
 dice.textContent=!t?TXT.bike_start:
  !r.length?TXT.bike_none:
  r.length===1?r[0][0]+": "+(r[0][1]||GEN):TXT.bike_many.replace("{n}",r.length);
}
q.addEventListener("input",busca);busca();

/* El vídeo solo corre cuando se ve */
var v=$("#clip");
if("IntersectionObserver"in window&&!quieto.matches)new IntersectionObserver(function(e){
 if(e[e.length-1].isIntersecting){var p=v.play();if(p)p.catch(function(){})}else v.pause();
},{threshold:.2}).observe(v);
else v.controls=true;

/* Enlace directo al último APK; si la API falla, quedan apuntando a la página de la versión */
fetch("https://api.github.com/repos/mgb1982/ridescreen-aa/releases/latest").then(function(r){return r.ok?r.json():null}).then(function(j){
 if(!j)return;
 var a=(j.assets||[]).filter(function(x){return/\.apk$/i.test(x.name)&&!/wear/i.test(x.name)})[0];if(!a)return;
 $$("[data-apk]").forEach(function(e){
  e.href=a.browser_download_url;var m=$(".apk-meta",e);
  if(m)m.textContent=TXT.a_btn_version.replace("{v}",(j.tag_name||"").replace(/^v/,"")).replace("{mb}",Math.round(a.size/1048576));
 });
}).catch(function(){});
})();
