// Generates the Quiet glass prototype artboards (.dc.html) for the OpenScanner design canvas.
// Run from this folder: `node gen.js && node ds.js`. Output goes to the parent folder (docs/design/prototype).
const fs = require('fs'), path = require('path');
const OUT = path.join(__dirname, '..');
fs.mkdirSync(OUT, { recursive: true });

const FONT = '<link href="https://fonts.googleapis.com/css2?family=Mona+Sans:wdth,wght@75..125,400..800&amp;display=swap" rel="stylesheet">';

// Tokens, materials and the shared motion vocabulary. Every animation's resting style is its end state,
// so reduce-motion (which turns animations off) always shows a complete screen.
const CSS = `body{margin:0}
.os{--paper:#161412;--ink:#F5F0E8;--ink2:rgba(245,240,232,.8);--ink3:rgba(245,240,232,.58);--hair:rgba(255,255,255,.09);--field:rgba(255,255,255,.06);--card:rgba(255,255,255,.035);--acc:#F2B13A;--accink:#2A1A00;--orb:radial-gradient(120% 120% at 30% 18%,rgba(255,234,179,.92) 0%,rgba(242,177,58,.66) 44%,rgba(176,108,18,.6) 100%);--orbrim:rgba(255,236,190,.65);--orbglow:rgba(242,177,58,.3);--orbink:#2A1A00;--glass:linear-gradient(140deg,rgba(255,255,255,.12) 0%,rgba(255,255,255,.05) 60%,rgba(255,255,255,.035) 100%);--frost:rgba(40,36,32,.95);--rim:rgba(255,255,255,.11);--rimtop:rgba(255,255,255,.16);--gshadow:0 14px 34px rgba(0,0,0,.4);--pshadow:0 14px 26px rgba(0,0,0,.5),0 2px 4px rgba(0,0,0,.3);--sheet:#EDEBE6;--light:rgba(255,236,200,.06);--shade:rgba(0,0,0,.42);--fade:rgba(17,15,13,.94);--relief:.3;--grain:.1;--scrim:rgba(8,7,6,.6);--mark:rgba(242,177,58,.32);transition:background-color .35s ease,color .35s ease}
.os.light{--paper:#F3EFE7;--ink:#221C14;--ink2:#4B4234;--ink3:#6B6152;--hair:rgba(40,30,15,.1);--field:rgba(40,30,15,.05);--card:rgba(255,255,255,.6);--acc:#955A09;--accink:#FFFFFF;--orb:radial-gradient(120% 120% at 30% 18%,rgba(255,243,214,.98) 0%,rgba(250,204,120,.82) 44%,rgba(214,146,40,.72) 100%);--orbrim:rgba(255,255,255,.9);--orbglow:rgba(214,146,40,.28);--orbink:#3A2400;--glass:linear-gradient(140deg,rgba(255,255,255,.82) 0%,rgba(255,255,255,.5) 55%,rgba(255,255,255,.38) 100%);--frost:rgba(252,250,246,.96);--rim:rgba(255,255,255,.95);--rimtop:#FFFFFF;--gshadow:0 12px 30px rgba(70,55,30,.15);--pshadow:0 1px 1px rgba(60,45,20,.1),0 12px 24px -8px rgba(60,45,20,.32);--sheet:#EAE6DE;--light:rgba(255,255,255,.6);--shade:rgba(90,70,40,.1);--fade:rgba(243,239,231,.94);--relief:.45;--grain:.16;--scrim:rgba(243,239,231,.6);--mark:rgba(214,146,40,.3)}
.glass{background:var(--glass);-webkit-backdrop-filter:blur(22px) saturate(150%);backdrop-filter:blur(22px) saturate(150%);border:1px solid var(--rim);box-shadow:inset 0 1px 0 var(--rimtop),var(--gshadow)}
.os.reduced .glass{-webkit-backdrop-filter:blur(10px) saturate(120%);backdrop-filter:blur(10px) saturate(120%)}
.os.frosted .glass{-webkit-backdrop-filter:none;backdrop-filter:none;background:var(--frost)}
.cam{background:rgba(28,25,22,.74);border:1px solid rgba(255,255,255,.1);box-shadow:inset 0 1px 0 rgba(255,255,255,.12),0 10px 26px rgba(0,0,0,.35);color:#F5F0E8}
.orb{background:var(--orb);-webkit-backdrop-filter:blur(16px) saturate(170%);backdrop-filter:blur(16px) saturate(170%);border:1px solid var(--orbrim);color:var(--orbink);box-shadow:inset 0 2px 1px rgba(255,255,255,.55),inset 0 -6px 14px rgba(0,0,0,.16),0 10px 26px var(--orbglow)}
.dock{-webkit-mask:radial-gradient(circle 48px at 50% 50%,transparent 47px,#000 48px);mask:radial-gradient(circle 48px at 50% 50%,transparent 47px,#000 48px)}
.ttl{font-family:'Mona Sans',system-ui,sans-serif;font-weight:700;font-stretch:118%;letter-spacing:-.02em}
.num{font-variant-numeric:tabular-nums}
.sheet>*{flex-shrink:0}
a{color:inherit;text-decoration:none}
button{font:inherit;color:inherit;cursor:pointer;border:0;background:none;padding:0;margin:0}
mark{background:linear-gradient(var(--mark),var(--mark)) no-repeat 0 0/100% 100%;color:inherit;border-radius:3px;padding:0 2px;animation:osMark .6s .45s cubic-bezier(.3,.7,.2,1) backwards}
.press{transition:transform .22s cubic-bezier(.2,.8,.2,1)}
.press:active{transform:scale(.96)}
.enter{animation:osRise .6s cubic-bezier(.2,.8,.2,1) backwards}
.deal{animation:osDeal .55s cubic-bezier(.2,.8,.2,1) backwards}
.pop{animation:osPop .42s cubic-bezier(.3,1.5,.5,1) backwards}
.dockin{animation:osDock .65s .28s cubic-bezier(.2,.9,.3,1) backwards}
.orbin{animation:osPop .5s .45s cubic-bezier(.3,1.5,.5,1) backwards,osBreath 4.5s 1.2s ease-in-out infinite}
.toast{animation:osToast .42s cubic-bezier(.2,.9,.3,1.2) both}
.sheetup{animation:osSheet .55s cubic-bezier(.2,.9,.25,1) both}
.scrim{animation:osFade .35s ease both}
.shimmer{background:linear-gradient(90deg,var(--ink3) 0%,var(--ink) 50%,var(--ink3) 100%);background-size:200% 100%;animation:osShimmer 1.6s linear infinite}
.check path{stroke-dasharray:24;animation:osCheck .5s .5s ease-out backwards}
.chip{transition:background-color .2s ease,color .2s ease,box-shadow .2s ease}
.tile{transition:box-shadow .2s ease,transform .3s cubic-bezier(.2,.9,.3,1.3)}
.knob{transition:left .34s cubic-bezier(.3,1.5,.5,1)}
.track{transition:background-color .2s ease}
.pg,.sh1,.sh2{transition:transform .4s cubic-bezier(.2,.9,.3,1.25)}
.stk:hover .sh2,.stk:focus-visible .sh2,.stk:active .sh2{transform:translate(-18px,-4px) rotate(-8deg)!important}
.stk:hover .sh1,.stk:focus-visible .sh1,.stk:active .sh1{transform:translate(18px,-4px) rotate(8deg)!important}
.stk:hover .pg,.stk:focus-visible .pg,.stk:active .pg{transform:translateY(-6px)}
.raw{clip-path:inset(100% 0 0 0)}
.devbar{opacity:0}
@keyframes osRise{from{opacity:0;transform:translateY(14px)}to{opacity:1;transform:none}}
@keyframes osDeal{from{opacity:0;transform:translateX(-26px) rotate(-6deg)}to{opacity:1;transform:none}}
@keyframes osPop{from{opacity:0;transform:scale(.6)}to{opacity:1;transform:none}}
@keyframes osDock{from{opacity:0;transform:translateY(28px)}to{opacity:1;transform:none}}
@keyframes osBreath{0%,100%{box-shadow:inset 0 2px 1px rgba(255,255,255,.55),inset 0 -6px 14px rgba(0,0,0,.16),0 10px 26px var(--orbglow)}50%{box-shadow:inset 0 2px 1px rgba(255,255,255,.55),inset 0 -6px 14px rgba(0,0,0,.16),0 14px 42px var(--orbglow)}}
@keyframes osToast{from{opacity:0;transform:translateY(24px) scale(.96)}to{opacity:1;transform:none}}
@keyframes osSheet{from{transform:translateY(100%)}to{transform:none}}
@keyframes osFade{from{opacity:0}to{opacity:1}}
@keyframes osFadeA{from{opacity:0;transform:translateY(6px)}to{opacity:1;transform:none}}
@keyframes osFadeB{from{opacity:0;transform:translateY(6px)}to{opacity:1;transform:none}}
@keyframes osTickA{from{opacity:0;transform:translateY(9px)}to{opacity:1;transform:none}}
@keyframes osTickB{from{opacity:0;transform:translateY(9px)}to{opacity:1;transform:none}}
@keyframes osBumpA{0%,100%{transform:none}40%{transform:scale(1.16)}}
@keyframes osBumpB{0%,100%{transform:none}40%{transform:scale(1.16)}}
@keyframes osShimmer{from{background-position:200% 0}to{background-position:0 0}}
@keyframes osMark{from{background-size:0% 100%}to{background-size:100% 100%}}
@keyframes osCheck{from{stroke-dashoffset:24}to{stroke-dashoffset:0}}
@keyframes osDevA{from{clip-path:inset(0 0 0 0)}to{clip-path:inset(100% 0 0 0)}}
@keyframes osDevB{from{clip-path:inset(0 0 0 0)}to{clip-path:inset(100% 0 0 0)}}
@keyframes osBarA{0%{opacity:0;transform:translateY(0)}8%,92%{opacity:1}100%{opacity:0;transform:translateY(372px)}}
@keyframes osBarB{0%{opacity:0;transform:translateY(0)}8%,92%{opacity:1}100%{opacity:0;transform:translateY(372px)}}
@media (prefers-reduced-motion: reduce){*,*::before,*::after{animation:none!important;transition:none!important}.fly{display:none!important}}`;

// Camera-only motion: edge search and lock, the auto-capture ring, flash and the fly-to-tray.
// One cycle is 3.2 s; the logic's 3.2 s timer captures at the end of each cycle.
const CAMCSS = `
.quad.live{animation:osWobble 3.2s ease-in-out infinite}
.quad.live .edge{animation:osLock 3.2s ease-out infinite}
.quad.live circle{transform-box:fill-box;transform-origin:center;animation:osDot 3.2s ease-out infinite}
.ring{stroke-dasharray:251.3;stroke-dashoffset:251.3}
.ring.live{animation:osRing 3.2s linear infinite}
.ringS{stroke-dasharray:100.5;stroke-dashoffset:100.5}
.ringS.live{animation:osRingS 3.2s linear infinite}
.flash{animation:osFlash .32s ease-out both}
.fly{position:absolute;left:56px;top:180px;width:284px;height:380px;transform-origin:0 0;animation:osFly .56s cubic-bezier(.4,.1,.2,1) both}
.moderow{transition:transform .45s cubic-bezier(.2,.9,.3,1)}
@keyframes osWobble{0%{transform:translate(-7px,5px) rotate(-1.4deg) scale(1.035)}10%{transform:translate(6px,-4px) rotate(1deg) scale(.98)}20%{transform:translate(-4px,2px) rotate(-.6deg) scale(1.015)}30%{transform:translate(2px,-1px) rotate(.2deg)}38%,100%{transform:none}}
@keyframes osLock{0%,37%{stroke-width:2.5;filter:drop-shadow(0 0 3px rgba(242,177,58,.35))}42%{stroke-width:5.5;filter:drop-shadow(0 0 14px rgba(242,177,58,.95))}52%,100%{stroke-width:2.5;filter:drop-shadow(0 0 6px rgba(242,177,58,.6))}}
@keyframes osDot{0%,37%{transform:scale(.8)}43%{transform:scale(1.4)}52%,100%{transform:none}}
@keyframes osRing{0%,42%{stroke-dashoffset:251.3}94%,100%{stroke-dashoffset:0}}
@keyframes osRingS{0%,42%{stroke-dashoffset:100.5}94%,100%{stroke-dashoffset:0}}
@keyframes osFlash{from{opacity:.7}to{opacity:0}}
@keyframes osFly{0%{transform:none;opacity:1}60%{opacity:1}100%{transform:translate(-30px,543px) rotate(-8deg) scale(.166);opacity:.45}}`;

const P = {
  search: '<circle cx="11" cy="11" r="7"></circle><path d="M20 20l-3.6-3.6"></path>',
  lib: '<rect x="4" y="3.5" width="12" height="15" rx="2"></rect><path d="M8 21h9a3 3 0 0 0 3-3V7"></path>',
  set: '<path d="M4 7h9M17 7h3M4 17h3M11 17h9"></path><circle cx="15" cy="7" r="2"></circle><circle cx="9" cy="17" r="2"></circle>',
  scan: '<path d="M4 8V6a2 2 0 0 1 2-2h2M16 4h2a2 2 0 0 1 2 2v2M20 16v2a2 2 0 0 1-2 2h-2M8 20H6a2 2 0 0 1-2-2v-2"></path><path d="M8 12h8"></path>',
  bolt: '<path d="M13 3 5.5 13.5H11L10 21l7.5-10.5H12z"></path>',
  x: '<path d="M6 6l12 12M18 6 6 18"></path>',
  chev: '<path d="m9.5 6 6 6-6 6"></path>',
  back: '<path d="m14.5 6-6 6 6 6"></path>',
  rot: '<path d="M20 11a8 8 0 1 0-2.3 5.7"></path><path d="M20 5v6h-6"></path>',
  crop: '<path d="M6 2v14a2 2 0 0 0 2 2h14"></path><path d="M18 22V8a2 2 0 0 0-2-2H2"></path>',
  cam: '<path d="M4 8a2 2 0 0 1 2-2h2l1.5-2h5L16 6h2a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2z"></path><circle cx="12" cy="12.5" r="3.5"></circle>',
  trash: '<path d="M4 7h16M10 11v6M14 11v6M5 7l1 12a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2l1-12M9 7V4h6v3"></path>',
  plus: '<path d="M12 5v14M5 12h14"></path>',
  check: '<path d="m5 12.5 4.5 4.5L19 7.5"></path>',
  copy: '<rect x="8" y="8" width="12" height="12" rx="2"></rect><path d="M16 8V6a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h2"></path>',
  share: '<circle cx="18" cy="5.5" r="2.5"></circle><circle cx="6" cy="12" r="2.5"></circle><circle cx="18" cy="18.5" r="2.5"></circle><path d="m8.2 10.8 7.6-4.1M8.2 13.2l7.6 4.1"></path>',
  save: '<path d="M12 4v11"></path><path d="m7 10 5 5 5-5"></path><path d="M5 20h14"></path>',
  print: '<path d="M7 9V4h10v5"></path><rect x="3.5" y="9" width="17" height="8" rx="2"></rect><path d="M7 14h10v6H7z"></path>',
  edit: '<path d="M4 20h4L19 9a2.8 2.8 0 0 0-4-4L4 16z"></path><path d="m13.5 6.5 4 4"></path>',
  text: '<path d="M5 6h14M12 6v13"></path>',
  shield: '<path d="M12 3 5 6v6c0 4.2 3 7.6 7 9 4-1.4 7-4.8 7-9V6z"></path>',
  globe: '<circle cx="12" cy="12" r="8.5"></circle><path d="M3.5 12h17M12 3.5c2.5 2.6 3.6 5.4 3.6 8.5s-1.1 5.9-3.6 8.5c-2.5-2.6-3.6-5.4-3.6-8.5s1.1-5.9 3.6-8.5z"></path>',
  undo: '<path d="M9 14 4 9l5-5"></path><path d="M4 9h10a6 6 0 0 1 0 12h-3"></path>'
};
const ic = (n, s = 24, w = 1.8) => `<svg width="${s}" height="${s}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="${w}" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${P[n]}</svg>`;

// Paper thumbnails as inline SVG (viewBox 100 x 130; receipts 64 x 130).
const R = (x, y, w, h, c, rx) => `<rect x="${+x.toFixed(1)}" y="${+y.toFixed(1)}" width="${+w.toFixed(1)}" height="${+h.toFixed(1)}" rx="${rx ?? 0.5}" fill="${c || '#D6DAD8'}"></rect>`;
function paperSvg(kind) {
  let s = '';
  if (kind === 'bill') {
    s += R(9, 9, 9, 9, '#21A191', 1) + R(22, 9.5, 36, 3.4, '#56615F') + R(22, 15.5, 24, 2) + R(64, 10, 27, 2);
    s += R(9, 27, 82, 19.5, '#EEF3F2', 1) + R(14, 31.5, 22, 2) + R(14, 37.5, 36, 5.5, '#26302E') + R(66, 39.5, 20, 2);
    for (let k = 0; k < 6; k++) s += R(9, 57 + k * 8, 44, 2) + R(75, 57 + k * 8, 16, 2);
    s += R(9, 108, 82, 0.7, '#C3C9C7') + R(58, 113, 33, 3.4, '#56615F');
  } else if (kind === 'letter') {
    s += R(9, 9, 9, 9, '#D2E7E3', 4.5) + R(22, 10.4, 30, 3.1, '#56615F') + R(22, 15.9, 20, 2);
    [82, 78, 84, 70, 80, 76, 83, 52, 0, 81, 79, 74, 84, 66, 0, 78, 83, 58].forEach((w, k) => { if (w) s += R(9, 31.2 + k * 4.8, w, 2) });
    s += R(9, 119.6, 26, 3.1, '#7D8785');
  } else if (kind === 'receipt') {
    s += R(16.6, 6.5, 30.7, 3.9, '#3F4947') + R(21.8, 13, 20.5, 2);
    for (let k = 0; k < 7; k++) s += R(7.7, 24.7 + k * 6.5, 28.2, 2) + R(43.5, 24.7 + k * 6.5, 12.8, 2);
    s += '<path d="M7.7 72.8H56.3M7.7 87H56.3" stroke="#B8BFBD" stroke-width="0.8" stroke-dasharray="1.6 1.4"></path>';
    s += R(7.7, 77, 21.8, 3.9, '#2B3533') + R(39.7, 77, 16.6, 3.9, '#2B3533') + R(14, 94, 35.8, 2) + R(19.2, 99.5, 25.6, 2);
    for (let k = 0; k < 12; k++) s += R(14 + k * 3.07, 110.5, k % 3 ? 1 : 1.9, 9, '#3A4442', 0);
  } else if (kind === 'id') {
    const card = (x, y) => R(x, y, 72, 35, '#F2F6F5', 3) + R(x, y, 72, 6.3, '#CFE5E0', 0) + R(x + 4.3, y + 1.4, 26, 3.5, '#2D7A71') + R(x + 4.3, y + 9.8, 17.3, 20.3, '#D2E7E3', 1.5) + R(x + 26, y + 10.5, 31.7, 3.1, '#3C4644') + R(x + 26, y + 16.1, 24.5, 2.4) + R(x + 26, y + 21, 36, 2.4) + R(x + 26, y + 25.9, 20, 2.4);
    s += card(14, 11.7) + card(14, 54.6) + R(14, 101, 40, 2) + R(14, 106.6, 28, 2);
  }
  return `<svg viewBox="0 0 ${kind === 'receipt' ? 64 : 100} 130" width="100%" height="100%" preserveAspectRatio="none" aria-hidden="true" style="display: block">${s}</svg>`;
}
// A page with optional sheets behind it. sh2/sh1/pg fan out on hover/press inside a `.stk` parent.
function thumb(kind, pages, extra) {
  let s = `<div style="position: relative; width: 100%; height: 100%${extra ? '; ' + extra : ''}">`;
  if (pages > 2) s += '<div class="sh2" style="position: absolute; inset: 0; background: var(--sheet); border-radius: 3px; box-shadow: var(--pshadow); transform: translate(8px, -8px) rotate(3deg); opacity: .8"></div>';
  if (pages > 1) s += '<div class="sh1" style="position: absolute; inset: 0; background: var(--sheet); border-radius: 3px; box-shadow: var(--pshadow); transform: translate(4px, -4px) rotate(1.5deg)"></div>';
  s += `<div class="pg" style="position: absolute; inset: ${kind === 'receipt' ? '0 18%' : '0'}; background: #FFFFFF; border-radius: 3px; box-shadow: var(--pshadow); overflow: hidden">${paperSvg(kind)}</div></div>`;
  return s;
}

const TEXTURE = `<svg width="390" height="844" viewBox="0 0 390 844" aria-hidden="true" style="position: absolute; inset: 0; pointer-events: none">
    <defs>
      <filter id="relief" x="0" y="0" width="100%" height="100%" color-interpolation-filters="sRGB"><feTurbulence type="fractalNoise" baseFrequency="0.035 0.05" numOctaves="5" seed="11"></feTurbulence><feDiffuseLighting lighting-color="#ffffff" surfaceScale="1.8" diffuseConstant="1"><feDistantLight azimuth="235" elevation="58"></feDistantLight></feDiffuseLighting><feComponentTransfer><feFuncR type="linear" slope="1.15" intercept="-0.44"></feFuncR><feFuncG type="linear" slope="1.15" intercept="-0.44"></feFuncG><feFuncB type="linear" slope="1.15" intercept="-0.44"></feFuncB></feComponentTransfer></filter>
      <filter id="grain" x="0" y="0" width="100%" height="100%"><feTurbulence type="fractalNoise" baseFrequency="0.9" numOctaves="2" seed="4" stitchTiles="stitch"></feTurbulence><feColorMatrix type="saturate" values="0"></feColorMatrix></filter>
    </defs>
    <rect width="390" height="844" filter="url(#relief)" style="mix-blend-mode: soft-light; opacity: var(--relief)"></rect>
    <rect width="390" height="844" filter="url(#grain)" style="mix-blend-mode: overlay; opacity: var(--grain)"></rect>
  </svg>
  <div aria-hidden="true" style="position: absolute; inset: 0; pointer-events: none; background: radial-gradient(110% 70% at 15% 0%, var(--light) 0%, rgba(0,0,0,0) 60%), radial-gradient(120% 80% at 100% 100%, var(--shade) 0%, rgba(0,0,0,0) 65%)"></div>`;

const PROPS = () => `{"theme":{"editor":"enum","options":["dark","light"],"default":"dark"},"glass":{"editor":"enum","options":["full","reduced","frosted"],"default":"full","section":"Material"},"$preview":{"width":390,"height":844}}`;
const ROOTVALS = `const theme = this.props.theme ?? 'dark';
    const glass = this.props.glass ?? 'full';
    const rootClass = 'os' + (theme === 'light' ? ' light' : '') + (glass === 'frosted' ? ' frosted' : glass === 'reduced' ? ' reduced' : '');`;
// Restarts a CSS animation on every change by alternating between two identical keyframes.
const ALT = `const alt = (k, a, b, rest) => k === 0 ? 'none' : (k % 2 ? a : b) + rest;`;

function file(title, body, logic, props, opts = {}) {
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>${title}</title>
<script src="./support.js"></script>
</head>
<body>
<x-dc>
<helmet>
${FONT}
<style>
${CSS}${opts.css || ''}
</style>
</helmet>
${body}
</x-dc>
<script type="text/x-dc" data-dc-script data-props='${props}'>
${logic}
</script>
</body>
</html>
`;
}
const screen = (cls, inner) => `<div class="${cls}" style="width: 390px; height: 844px; box-sizing: border-box; position: relative; overflow: hidden; background: var(--paper); color: var(--ink); font-family: 'Mona Sans', system-ui, sans-serif">
  ${TEXTURE}
${inner}
</div>`;
const dl = (s) => `animation-delay: ${s}s`;

function dock(active) {
  const item = (href, icon, label, on) => `<a href="${href}"${on ? ' aria-current="page"' : ''} class="press" style="width: 64px; height: 60px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 4px; color: ${on ? 'var(--ink)' : 'var(--ink3)'}">${ic(icon, 23, 1.8)}<span style="font-size: 10.5px; font-weight: 600">${label}</span><span style="width: 4px; height: 4px; border-radius: 2px; background: ${on ? 'var(--ink)' : 'transparent'}"></span></a>`;
  return `  <div aria-hidden="true" style="position: absolute; left: 0; right: 0; bottom: 0; height: 200px; pointer-events: none; background: linear-gradient(rgba(0,0,0,0), var(--fade) 74%)"></div>
  <nav aria-label="Main" class="glass dock dockin" style="position: absolute; left: 58px; right: 58px; bottom: 24px; height: 74px; border-radius: 37px; display: flex; align-items: center; justify-content: space-between; padding: 0 20px; box-sizing: border-box">
    ${item('Main.dc.html', 'lib', 'Library', active === 'lib')}
    ${item('Settings.dc.html', 'set', 'Settings', active === 'set')}
  </nav>
  <a href="Camera.dc.html" aria-label="Scan" class="orb orbin press" style="position: absolute; left: 157px; bottom: 23px; width: 76px; height: 76px; border-radius: 38px; display: flex; align-items: center; justify-content: center; box-sizing: border-box">
    <span aria-hidden="true" style="position: absolute; left: 13px; top: 9px; width: 32px; height: 15px; border-radius: 50%; background: radial-gradient(closest-side, rgba(255,255,255,.75), rgba(255,255,255,0)); transform: rotate(-20deg)"></span>
    <span style="position: relative; display: flex">${ic('scan', 30, 1.9)}</span>
  </a>`;
}

/* ---------- Library (Main) ---------- */
function libDoc(d) {
  const status = d.status ? `<span style="display: flex; align-items: center; gap: 8px; margin-top: 5px"><span style="width: 56px; height: 3px; border-radius: 2px; background: var(--hair); overflow: hidden; display: block"><span class="shimmer" style="display: block; width: 64%; height: 100%"></span></span><span class="num" style="font-size: 11.5px; color: var(--ink3)">${d.status}</span></span>` : '';
  return `<a href="Document.dc.html" class="press stk enter" style="display: flex; flex-direction: column; gap: 10px; ${dl(d.delay)}">
        <span style="position: relative; display: block; height: 186px">${thumb(d.k, d.p)}</span>
        <span style="display: block"><span style="display: block; font-weight: 600; font-size: 15px; line-height: 1.25">${d.t}</span><span class="num" style="display: block; font-size: 12.5px; color: var(--ink3); margin-top: 2px">${d.m}</span>${status}</span>
      </a>`;
}
const MAIN = screen('{{rootClass}}', `  <div style="position: absolute; left: 22px; right: 22px; top: 56px; display: flex; flex-direction: column">
    <h1 class="ttl enter" style="margin: 0; font-size: 36px; line-height: 1.1">Library</h1>
    <p class="num enter" style="margin: 4px 0 0; font-size: 14px; color: var(--ink3); ${dl(.04)}">214 documents · 1.2 GB on this phone</p>
    <a href="Search.dc.html" class="press enter" style="margin-top: 18px; height: 48px; border-radius: 16px; background: var(--field); display: flex; align-items: center; gap: 10px; padding: 0 16px; color: var(--ink3); font-size: 15px; ${dl(.08)}">${ic('search', 20, 1.9)}Search text in 214 documents</a>
    <a href="Camera.dc.html" class="glass press enter" style="margin-top: 14px; border-radius: 22px; padding: 14px 16px; display: flex; gap: 14px; align-items: center; ${dl(.12)}">
      <span style="position: relative; display: block; width: 38px; height: 50px; flex: none">${thumb('letter', 3)}</span>
      <span style="flex: 1; min-width: 0"><span style="display: block; font-weight: 600; font-size: 15px">Unfinished scan</span><span class="num" style="display: block; font-size: 13px; color: var(--ink3)">4 pages from 08:55 · keep going</span></span>
      <span style="color: var(--ink3); display: flex">${ic('chev', 20, 2)}</span>
    </a>
    <h2 class="enter" style="margin: 24px 0 12px; font-size: 13px; font-weight: 600; color: var(--ink3); ${dl(.16)}">Today</h2>
    <div style="display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px">
      ${libDoc({ t: 'Scan 6 Oct, 09:12', k: 'bill', p: 3, m: '3 pages · 09:12', status: 'Reading text 64%', delay: .2 })}
      ${libDoc({ t: 'Corner Café receipt', k: 'receipt', p: 1, m: '1 page · 08:47', delay: .25 })}
    </div>
    <h2 class="enter" style="margin: 24px 0 12px; font-size: 13px; font-weight: 600; color: var(--ink3); ${dl(.3)}">This week</h2>
    <div style="display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px">
      ${libDoc({ t: 'Apartment lease', k: 'letter', p: 12, m: '12 pages · Mon', delay: .34 })}
      ${libDoc({ t: 'Driving licence', k: 'id', p: 1, m: '1 page · Sun', delay: .38 })}
    </div>
  </div>
${dock('lib')}`);
const MAIN_LOGIC = `class Component extends DCLogic {
  renderVals() {
    ${ROOTVALS}
    return { rootClass };
  }
}`;

/* ---------- Camera (always dark) ---------- */
const SPEC = [[.08, .2, .075, 10, '#2aa597'], [.25, .6, .07, 5, '#6b706c'], [.25, .46, .11, 3], [.64, .92, .075, 3], [.1, .42, .24, 3], [.1, .5, .3, 9, '#3b403d'], [.66, .88, .31, 3]];
for (let k = 0; k < 6; k++) { SPEC.push([.08, .54, .43 + k * .065, 3]); SPEC.push([.74, .92, .43 + k * .065, 3]) }
SPEC.push([.08, .92, .85, 1.5, '#c4bfb5'], [.6, .92, .9, 5, '#6b706c']);
const bil = (c, u, v) => [(1 - v) * ((1 - u) * c[0][0] + u * c[1][0]) + v * ((1 - u) * c[3][0] + u * c[2][0]), (1 - v) * ((1 - u) * c[0][1] + u * c[1][1]) + v * ((1 - u) * c[3][1] + u * c[2][1])];
const pts = c => c.map(p => p[0].toFixed(1) + ',' + p[1].toFixed(1)).join(' ');
// A photographed page on a table with the detection overlay in a `.quad` group.
// quadClass is an attribute value such as "quad {{liveClass}}" or "quad live".
function sceneSvg(c, w, h, quadClass, origin, scale = 1) {
  const sh = c.map(p => [p[0] + 8 * scale, p[1] + 14 * scale]);
  let ln = ''; SPEC.forEach(([u0, u1, v, sw, col]) => { const a = bil(c, u0, v), b = bil(c, u1, v); ln += `<line x1="${a[0].toFixed(1)}" y1="${a[1].toFixed(1)}" x2="${b[0].toFixed(1)}" y2="${b[1].toFixed(1)}" stroke="${col || '#bdb8ae'}" stroke-width="${((sw || 3) * scale).toFixed(1)}" stroke-linecap="round"></line>` });
  return `<svg width="${w}" height="${h}" viewBox="0 0 ${w} ${h}" aria-hidden="true" style="position: absolute; inset: 0">
    <defs><filter id="sblur" x="-20%" y="-20%" width="140%" height="140%"><feGaussianBlur stdDeviation="${10 * scale}"></feGaussianBlur></filter><linearGradient id="raw" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#F4F2EC"></stop><stop offset=".7" stop-color="#E4E0D7"></stop><stop offset="1" stop-color="#CFCAC0"></stop></linearGradient></defs>
    <polygon points="${pts(sh)}" fill="rgba(0,0,0,.5)" filter="url(#sblur)"></polygon>
    <polygon points="${pts(c)}" fill="url(#raw)"></polygon>
    ${ln}
    <g class="${quadClass}" style="transform-origin: ${origin}">
      <polygon class="edge" points="${pts(c)}" fill="rgba(242,177,58,.02)" stroke="#F2B13A" stroke-width="2.5" stroke-linejoin="round" style="filter: drop-shadow(0 0 6px rgba(242,177,58,.6))"></polygon>
      ${c.map(p => `<circle cx="${p[0]}" cy="${p[1]}" r="${6 * scale}" fill="#FFFFFF" stroke="#F2B13A" stroke-width="${2.5 * scale}"></circle>`).join('')}
    </g>
  </svg>`;
}
const MODE_W = [64, 82, 50, 56, 66, 40];
const CAMERA = `<div class="os" style="width: 390px; height: 844px; box-sizing: border-box; position: relative; overflow: hidden; background: #000000; color: #F5F0E8; font-family: 'Mona Sans', system-ui, sans-serif">
  <div aria-hidden="true" style="position: absolute; inset: 0; background: radial-gradient(120% 75% at 50% 38%, #3B3732 0%, #1D1B19 58%, #0B0A09 100%)"></div>
  ${sceneSvg([[70, 196], [322, 180], [340, 544], [56, 560]], 390, 844, 'quad {{liveClass}}', '195px 370px')}
  <sc-if value="{{fly}}" hint-placeholder-val="{{ false }}"><div class="fly" aria-hidden="true"><div style="position: absolute; inset: 0; background: #FFFFFF; border-radius: 3px; box-shadow: 0 20px 40px rgba(0,0,0,.5); overflow: hidden">${paperSvg('bill')}</div></div></sc-if>
  <sc-if value="{{flash}}" hint-placeholder-val="{{ false }}"><div class="flash" aria-hidden="true" style="position: absolute; inset: 0; background: #FFFFFF"></div></sc-if>
  <div style="position: absolute; left: 18px; right: 18px; top: 48px; display: flex; justify-content: space-between; align-items: center">
    <a href="Main.dc.html" aria-label="Close camera" class="cam press" style="width: 44px; height: 44px; border-radius: 22px; display: flex; align-items: center; justify-content: center">${ic('x', 22, 2)}</a>
    <button onClick="{{toggleAuto}}" aria-pressed="{{autoPressed}}" class="cam press" style="height: 44px; border-radius: 22px; padding: 0 16px; display: flex; align-items: center; gap: 8px; font-weight: 600; font-size: 14px"><span style="width: 7px; height: 7px; border-radius: 4px; background: {{autoDot}}; transition: background .2s"></span>{{autoLabel}}</button>
    <button onClick="{{toggleTorch}}" aria-pressed="{{torchPressed}}" aria-label="Torch" class="cam press" style="width: 44px; height: 44px; border-radius: 22px; display: flex; align-items: center; justify-content: center; color: {{torchColor}}; transition: color .2s">${ic('bolt', 20, 1.9)}</button>
  </div>
  <div style="position: absolute; left: 0; right: 0; top: 112px; display: flex; justify-content: center">
    <p role="status" aria-live="polite" class="cam" style="margin: 0; height: 34px; border-radius: 17px; padding: 0 14px; display: flex; align-items: center; font-weight: 600; font-size: 13px; animation: {{hintAnim}}">{{hint}}</p>
  </div>
  <div aria-hidden="true" class="cam" style="position: absolute; left: 0; right: 0; bottom: 0; height: 226px; border-radius: 30px 30px 0 0; border-bottom: 0"></div>
  <div style="position: absolute; left: 0; right: 0; bottom: 160px; height: 48px; overflow: hidden; -webkit-mask: linear-gradient(90deg, transparent 0%, #000 16%, #000 84%, transparent 100%); mask: linear-gradient(90deg, transparent 0%, #000 16%, #000 84%, transparent 100%)">
    <div role="radiogroup" aria-label="Scan mode" class="moderow" style="position: absolute; left: 0; top: 0; display: flex; gap: 8px; transform: translateX({{modeShift}}px)">
      <sc-for list="{{modes}}" as="m" hint-placeholder-count="6">
        <button role="radio" aria-checked="{{m.checked}}" onClick="{{m.pick}}" style="width: {{m.width}}; min-height: 44px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px; font-weight: 600; font-size: 13.5px; white-space: nowrap; color: {{m.color}}; transition: color .25s">{{m.label}}<span style="width: 4px; height: 4px; border-radius: 2px; background: {{m.dot}}; transition: background .25s"></span></button>
      </sc-for>
    </div>
  </div>
  <div style="position: absolute; left: 26px; right: 26px; bottom: 46px; display: flex; justify-content: space-between; align-items: center">
    <a href="Review.dc.html" aria-label="Review captured pages" style="position: relative; display: block; width: 48px; height: 62px; --pshadow: 0 4px 10px rgba(0,0,0,.4); --sheet: #EDEBE6; animation: {{trayAnim}}">${thumb('bill', 2)}<span class="num" style="position: absolute; right: -10px; top: -10px; min-width: 24px; height: 24px; border-radius: 12px; background: #F5F0E8; color: #1A1714; font-weight: 700; font-size: 12px; display: flex; align-items: center; justify-content: center; overflow: hidden"><span style="display: block; animation: {{tickAnim}}">{{pages}}</span></span></a>
    <button onClick="{{shoot}}" aria-label="Capture page" class="press" style="width: 88px; height: 88px; border-radius: 44px; display: flex; align-items: center; justify-content: center">
      <svg width="88" height="88" viewBox="0 0 88 88" aria-hidden="true"><circle cx="44" cy="44" r="40" fill="none" stroke="rgba(255,255,255,.85)" stroke-width="4"></circle><circle class="ring {{liveClass}}" cx="44" cy="44" r="40" fill="none" stroke="#F2B13A" stroke-width="4" stroke-linecap="round" transform="rotate(-90 44 44)"></circle><circle cx="44" cy="44" r="32" fill="#F4F2EE"></circle></svg>
    </button>
    <a href="Review.dc.html" class="cam press" style="height: 46px; border-radius: 23px; padding: 0 16px 0 20px; display: flex; align-items: center; gap: 4px; font-weight: 700; font-size: 15px">Done${ic('chev', 18, 2.2)}</a>
  </div>
</div>`;
const CAMERA_LOGIC = `class Component extends DCLogic {
  constructor(props) {
    super(props);
    this.state = { mode: 1, auto: true, torch: false, pages: 2, flash: false, fly: false, n: 0, h: 0 };
    this.timers = [];
  }
  componentDidMount() { this.startAuto(); }
  componentWillUnmount() { clearInterval(this.iv); this.timers.forEach(clearTimeout); }
  // One auto-capture per 3.2 s ring cycle (the CSS animations share the same period).
  startAuto() {
    clearInterval(this.iv);
    this.iv = setInterval(() => { if (this.state.auto && this.state.pages < 12) this.capture(); }, 3200);
  }
  capture() {
    if (this.state.fly) return;
    this.setState({ flash: true, fly: true });
    this.timers.push(setTimeout(() => this.setState({ flash: false }), 320));
    this.timers.push(setTimeout(() => this.setState({ fly: false, pages: this.state.pages + 1, n: this.state.n + 1 }), 560));
  }
  renderVals() {
    const s = this.state;
    ${ALT}
    const labels = ['ID card', 'Document', 'Book', 'Board', 'Receipt', 'QR'];
    const hints = ['Front side · fit the card in the frame', 'Hold still', 'Spread found · pages 34–35', 'Glare reduced · hold steady', 'Keep the whole receipt in view', 'Point at a code'];
    const widths = ${JSON.stringify(MODE_W)};
    let x = 0;
    const centers = widths.map((w) => { const c = x + w / 2; x += w + 8; return c; });
    const live = s.auto && s.pages < 12;
    return {
      modes: labels.map((label, i) => ({
        label,
        width: widths[i] + 'px',
        checked: i === s.mode ? 'true' : 'false',
        color: i === s.mode ? '#F5F0E8' : 'rgba(245,240,232,.5)',
        dot: i === s.mode ? '#F2B13A' : 'transparent',
        pick: () => this.setState({ mode: i, h: s.h + 1 })
      })),
      modeShift: String(Math.round(195 - centers[s.mode])),
      hint: !s.auto ? 'Tap the shutter to capture' : s.pages >= 12 ? '12 pages · tap Done to review' : hints[s.mode],
      hintAnim: alt(s.h, 'osFadeA', 'osFadeB', ' .35s ease both'),
      liveClass: live ? 'live' : '',
      autoLabel: s.auto ? 'Auto-capture' : 'Manual',
      autoPressed: s.auto ? 'true' : 'false',
      autoDot: s.auto ? '#F2B13A' : 'rgba(245,240,232,.35)',
      torchPressed: s.torch ? 'true' : 'false',
      torchColor: s.torch ? '#F2B13A' : '#F5F0E8',
      pages: String(s.pages),
      trayAnim: alt(s.n, 'osBumpA', 'osBumpB', ' .45s cubic-bezier(.3,1.5,.5,1)'),
      tickAnim: alt(s.n, 'osTickA', 'osTickB', ' .3s ease-out both'),
      flash: s.flash,
      fly: s.fly,
      toggleAuto: () => { const on = !s.auto; this.setState({ auto: on, h: s.h + 1 }); if (on) this.startAuto(); },
      toggleTorch: () => this.setState({ torch: !s.torch }),
      shoot: () => this.capture()
    };
  }
}`;

/* ---------- Review ---------- */
const FILTERS = [['Auto', 'none'], ['Original', 'sepia(.35) brightness(.92) contrast(.9)'], ['Color', 'saturate(1.5) contrast(1.05)'], ['Gray', 'grayscale(1)'], ['B&amp;W', 'grayscale(1) contrast(2.4) brightness(1.08)']];
const handle = (pos, i) => `<span aria-hidden="true" class="pop" style="position: absolute; ${pos}; width: 22px; height: 22px; border-radius: 11px; background: #FFFFFF; box-shadow: 0 2px 8px rgba(0,0,0,.35), 0 0 0 1px rgba(0,0,0,.06); ${dl(1.35 + i * .05)}"></span>`;
const bar = (pos, w, h, i) => `<span aria-hidden="true" class="pop" style="position: absolute; ${pos}; width: ${w}px; height: ${h}px; border-radius: 4px; background: #FFFFFF; box-shadow: 0 2px 6px rgba(0,0,0,.3); ${dl(1.55 + i * .04)}"></span>`;
const REVIEW = screen('{{rootClass}}', `  <div style="position: absolute; left: 12px; right: 20px; top: 44px; display: flex; align-items: center; gap: 6px">
    <a href="Camera.dc.html" aria-label="Back to camera" class="press" style="width: 44px; height: 44px; display: flex; align-items: center; justify-content: center">${ic('back', 24, 2)}</a>
    <div style="flex: 1; min-width: 0"><h1 class="ttl" style="margin: 0; font-size: 22px; line-height: 1.15">Review</h1><p class="num" style="margin: 0; font-size: 12.5px; color: var(--ink3)">{{sub}}</p></div>
    <button onClick="{{reset}}" class="press" style="min-height: 44px; padding: 0 6px; font-weight: 600; font-size: 14px; color: var(--ink2)">Reset</button>
  </div>
  <div style="position: absolute; left: 92px; top: 122px; width: 206px; height: 372px; transform: {{pageTransform}}; transition: transform .45s cubic-bezier(.3,1.3,.5,1)">
    <div style="position: absolute; inset: 0; background: #FFFFFF; border-radius: 3px; box-shadow: var(--pshadow); overflow: hidden; filter: {{filterCss}}; transition: filter .3s ease">
      <sc-if value="{{isBill}}" hint-placeholder-val="{{ true }}">${paperSvg('bill')}</sc-if>
      <sc-if value="{{isLetter}}" hint-placeholder-val="{{ false }}">${paperSvg('letter')}</sc-if>
      <div class="raw" aria-hidden="true" style="position: absolute; inset: 0; background: radial-gradient(70% 60% at 85% 95%, rgba(90,75,55,.6), rgba(90,75,55,0) 70%), linear-gradient(150deg, #E9E3D6, #C6BDAA); mix-blend-mode: multiply; animation: {{devAnim}}"></div>
    </div>
    <div class="devbar" aria-hidden="true" style="position: absolute; left: -10px; right: -10px; top: 0; height: 3px; border-radius: 2px; background: #FFE9B8; box-shadow: 0 0 16px 5px rgba(242,177,58,.7); animation: {{barAnim}}"></div>
    <sc-if value="{{crop}}" hint-placeholder-val="{{ true }}">
      <div style="position: absolute; inset: 0; border: 1.5px solid rgba(255,255,255,.95); box-shadow: 0 0 0 1px rgba(0,0,0,.12)">
        ${handle('left: -12px; top: -12px', 0)}${handle('right: -12px; top: -12px', 1)}${handle('right: -12px; bottom: -12px', 2)}${handle('left: -12px; bottom: -12px', 3)}
        ${bar('left: 88px; top: -4px', 30, 7, 0)}${bar('right: -4px; top: 171px', 7, 30, 1)}${bar('left: 88px; bottom: -4px', 30, 7, 2)}${bar('left: -4px; top: 171px', 7, 30, 3)}
      </div>
    </sc-if>
  </div>
  <div style="position: absolute; left: 0; right: 0; top: 528px; display: flex; justify-content: center; gap: 10px">
    ${['bill', 'letter', 'letter'].map((k, i) => `<button onClick="{{pick${i}}}" aria-label="Page ${i + 1}" class="tile deal" style="position: relative; width: 38px; height: 50px; border-radius: 5px; box-shadow: {{ring${i}}}; ${dl(.15 + i * .06)}"><span style="position: absolute; inset: 0; background: #FFFFFF; border-radius: 4px; overflow: hidden">${paperSvg(k)}</span></button>`).join('\n    ')}
    <a href="Camera.dc.html" aria-label="Add pages" class="press deal" style="width: 38px; height: 50px; border-radius: 5px; border: 1.5px dashed var(--ink3); box-sizing: border-box; display: flex; align-items: center; justify-content: center; color: var(--ink3); ${dl(.33)}">${ic('plus', 18, 2)}</a>
  </div>
  <div role="radiogroup" aria-label="Filter" style="position: absolute; left: 0; right: 0; top: 604px; display: flex; justify-content: center; gap: 12px">
    ${FILTERS.map(([n, f], i) => `<button role="radio" aria-checked="{{fa${i}}}" onClick="{{f${i}}}" class="enter" style="display: flex; flex-direction: column; align-items: center; gap: 7px; ${dl(.2 + i * .05)}">
      <span class="tile" style="position: relative; display: block; width: 56px; height: 72px; border-radius: 10px; box-shadow: {{fr${i}}}; transform: {{ft${i}}}"><span style="position: absolute; inset: 4px; background: #FFFFFF; border-radius: 6px; overflow: hidden; filter: ${f}">${paperSvg('bill')}</span></span>
      <span style="font-size: 12px; font-weight: 600; color: {{fc${i}}}; transition: color .2s">${n}</span>
    </button>`).join('\n    ')}
  </div>
  <div aria-hidden="true" style="position: absolute; left: 0; right: 0; top: 722px; height: 1px; background: var(--hair)"></div>
  <div class="dockin" style="position: absolute; left: 14px; right: 18px; bottom: 28px; display: flex; align-items: center; gap: 4px">
    <button onClick="{{rotate}}" class="press" style="width: 56px; min-height: 52px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 4px; color: var(--ink2)">${ic('rot', 22, 1.8)}<span style="font-size: 11px; font-weight: 600">Rotate</span></button>
    <button onClick="{{toggleCrop}}" aria-pressed="{{cropPressed}}" class="press" style="width: 56px; min-height: 52px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 4px; color: {{cropColor}}">${ic('crop', 22, 1.8)}<span style="font-size: 11px; font-weight: 600">Crop</span></button>
    <a href="Camera.dc.html" class="press" style="width: 56px; min-height: 52px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 4px; color: var(--ink2)">${ic('cam', 22, 1.8)}<span style="font-size: 11px; font-weight: 600">Retake</span></a>
    <a href="Document.dc.html" class="press" style="margin-left: auto; white-space: nowrap; height: 54px; border-radius: 27px; padding: 0 22px; background: var(--acc); color: var(--accink); display: flex; align-items: center; font-weight: 700; font-size: 15.5px; box-shadow: 0 10px 22px -10px var(--orbglow)">Save <span class="num" style="margin-left: 5px">3 pages</span></a>
  </div>`);
const REVIEW_LOGIC = `class Component extends DCLogic {
  constructor(props) {
    super(props);
    this.state = { page: 0, filter: 0, rot: 0, crop: true, d: 1 };
  }
  renderVals() {
    ${ROOTVALS}
    ${ALT}
    const s = this.state;
    const names = ['Auto', 'Original', 'Color', 'Gray', 'B&W'];
    const css = ['none', 'sepia(.35) brightness(.92) contrast(.9)', 'saturate(1.5) contrast(1.05)', 'grayscale(1)', 'grayscale(1) contrast(2.4) brightness(1.08)'];
    const ring = (on) => on ? '0 0 0 2px var(--ink)' : '0 0 0 1px var(--hair)';
    const v = {
      rootClass,
      sub: 'Page ' + (s.page + 1) + ' of 3 · ' + names[s.filter],
      filterCss: css[s.filter],
      isBill: s.page === 0,
      isLetter: s.page !== 0,
      devAnim: alt(s.d, 'osDevA', 'osDevB', ' 1.15s .3s cubic-bezier(.45,0,.2,1) both'),
      barAnim: alt(s.d, 'osBarA', 'osBarB', ' 1.15s .3s cubic-bezier(.45,0,.2,1) both'),
      pageTransform: s.rot % 180 ? 'rotate(' + s.rot + 'deg) scale(.56)' : 'rotate(' + s.rot + 'deg)',
      crop: s.crop,
      cropPressed: s.crop ? 'true' : 'false',
      cropColor: s.crop ? 'var(--ink)' : 'var(--ink2)',
      rotate: () => this.setState({ rot: s.rot + 90 }),
      toggleCrop: () => this.setState({ crop: !s.crop }),
      reset: () => this.setState({ filter: 0, rot: 0, crop: true, d: s.d + 1 })
    };
    [0, 1, 2].forEach((i) => { v['pick' + i] = () => { if (s.page !== i) this.setState({ page: i, d: s.d + 1 }); }; v['ring' + i] = ring(s.page === i); });
    [0, 1, 2, 3, 4].forEach((i) => {
      v['f' + i] = () => this.setState({ filter: i });
      v['fa' + i] = s.filter === i ? 'true' : 'false';
      v['fr' + i] = ring(s.filter === i);
      v['ft' + i] = s.filter === i ? 'translateY(-3px)' : 'none';
      v['fc' + i] = s.filter === i ? 'var(--ink)' : 'var(--ink3)';
    });
    return v;
  }
}`;

/* ---------- Document ---------- */
const docPage = (k, n) => `<a href="Review.dc.html" aria-label="Edit page ${n}" class="press deal" style="display: flex; flex-direction: column; align-items: center; gap: 6px; ${dl(.14 + n * .06)}"><span style="position: relative; display: block; width: 100%; height: 102px">${thumb(k, 1)}</span><span class="num" style="font-size: 11.5px; color: var(--ink3)">${n}</span></a>`;
const DOCUMENT = screen('{{rootClass}}', `  <div style="position: absolute; left: 12px; right: 12px; top: 44px; display: flex; align-items: center; justify-content: space-between">
    <a href="Main.dc.html" aria-label="Back to library" class="press" style="width: 44px; height: 44px; display: flex; align-items: center; justify-content: center">${ic('back', 24, 2)}</a>
    <a href="Review.dc.html" class="press" style="min-height: 44px; padding: 0 10px; display: flex; align-items: center; gap: 6px; font-weight: 600; font-size: 14px; color: var(--ink2)">${ic('edit', 18, 1.8)}Edit</a>
  </div>
  <div style="position: absolute; left: 22px; right: 22px; top: 100px; display: flex; flex-direction: column">
    <h1 class="ttl enter" style="margin: 0; font-size: 28px; line-height: 1.15">Scan 6 Oct, 09:12</h1>
    <p class="num enter" style="margin: 6px 0 0; font-size: 13.5px; color: var(--ink3); ${dl(.05)}">3 pages · 1.9 MB · A4 · saved 09:14</p>
    <div class="enter" style="display: flex; gap: 8px; margin-top: 14px; flex-wrap: wrap; ${dl(.1)}">
      <span style="height: 32px; border-radius: 16px; padding: 0 12px; display: flex; align-items: center; gap: 6px; background: var(--field); font-size: 13px; font-weight: 600"><span class="check" style="display: flex">${ic('check', 15, 2.2)}</span>Searchable text</span>
      <span style="height: 32px; border-radius: 16px; padding: 0 12px; display: flex; align-items: center; gap: 6px; background: var(--field); font-size: 13px; font-weight: 600; color: var(--ink2)">${ic('globe', 15, 1.8)}English</span>
    </div>
    <div style="display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; margin-top: 22px">
      ${docPage('bill', 1)}${docPage('letter', 2)}${docPage('letter', 3)}
      <a href="Camera.dc.html" class="press deal" style="display: flex; flex-direction: column; align-items: center; gap: 6px; ${dl(.38)}"><span style="width: 100%; height: 102px; border-radius: 4px; border: 1.5px dashed var(--ink3); box-sizing: border-box; display: flex; align-items: center; justify-content: center; color: var(--ink3)">${ic('plus', 20, 2)}</span><span style="font-size: 11.5px; color: var(--ink3)">Add</span></a>
    </div>
    <section aria-label="Recognized text" class="enter" style="margin-top: 22px; border-radius: 20px; background: var(--card); border: 1px solid var(--hair); padding: 16px 18px; ${dl(.3)}">
      <div style="display: flex; align-items: center; justify-content: space-between"><h2 style="margin: 0; font-size: 13px; font-weight: 600; color: var(--ink3)">Text on page 1</h2><button onClick="{{copy}}" class="press" style="min-height: 36px; display: flex; align-items: center; gap: 6px; font-weight: 600; font-size: 13px; color: var(--ink2)">${ic('copy', 16, 1.8)}Copy all</button></div>
      <p style="margin: 8px 0 0; font-size: 14.5px; line-height: 1.55; color: var(--ink2)">CITY POWER &amp; WATER<br>Statement · September 2026 · Account 4471-209<br>Amount due <span class="num">$84.20</span> · due 14 Oct 2026<br>Previous balance <span class="num">$79.65</span> · payment received, thank you</p>
    </section>
  </div>
  <div aria-hidden="true" style="position: absolute; left: 0; right: 0; bottom: 0; height: 170px; pointer-events: none; background: linear-gradient(rgba(0,0,0,0), var(--fade) 70%)"></div>
  <sc-if value="{{showToast}}" hint-placeholder-val="{{ false }}">
    <div role="status" class="glass toast" style="position: absolute; left: 18px; right: 18px; bottom: 112px; height: 52px; border-radius: 18px; display: flex; align-items: center; justify-content: space-between; padding: 0 8px 0 16px; box-sizing: border-box; font-size: 14px; font-weight: 600">{{toastText}}<sc-if value="{{canUndo}}" hint-placeholder-val="{{ false }}"><button onClick="{{undo}}" class="press" style="min-height: 44px; padding: 0 12px; display: flex; align-items: center; gap: 6px; font-weight: 700">${ic('undo', 16, 2)}Undo</button></sc-if></div>
  </sc-if>
  <div class="glass dockin" style="position: absolute; left: 16px; right: 16px; bottom: 24px; height: 72px; border-radius: 26px; display: flex; align-items: center; gap: 4px; padding: 0 10px 0 8px; box-sizing: border-box">
    <a href="Share.dc.html" class="press" style="height: 52px; border-radius: 20px; padding: 0 20px; background: var(--acc); color: var(--accink); display: flex; align-items: center; gap: 8px; font-weight: 700; font-size: 15.5px">${ic('share', 20, 2)}Share</a>
    <a href="Review.dc.html" class="press" style="flex: 1; min-height: 52px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 3px; color: var(--ink2)">${ic('crop', 21, 1.8)}<span style="font-size: 11px; font-weight: 600">Edit</span></a>
    <button onClick="{{copy}}" class="press" style="flex: 1; min-height: 52px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 3px; color: var(--ink2)">${ic('text', 21, 1.8)}<span style="font-size: 11px; font-weight: 600">Copy text</span></button>
    <button onClick="{{del}}" class="press" style="flex: 1; min-height: 52px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 3px; color: var(--ink2)">${ic('trash', 21, 1.8)}<span style="font-size: 11px; font-weight: 600">Delete</span></button>
  </div>`);
const DOCUMENT_LOGIC = `class Component extends DCLogic {
  constructor(props) {
    super(props);
    this.state = { toast: null };
  }
  componentWillUnmount() { clearTimeout(this.t); }
  show(kind) {
    clearTimeout(this.t);
    this.setState({ toast: null });
    setTimeout(() => this.setState({ toast: kind }), 0);
    this.t = setTimeout(() => this.setState({ toast: null }), kind === 'trash' ? 5000 : 2200);
  }
  renderVals() {
    ${ROOTVALS}
    const t = this.state.toast;
    return {
      rootClass,
      showToast: t !== null,
      toastText: t === 'trash' ? 'Moved to trash' : 'Text copied',
      canUndo: t === 'trash',
      copy: () => this.show('copied'),
      del: () => this.show('trash'),
      undo: () => { clearTimeout(this.t); this.setState({ toast: null }); }
    };
  }
}`;

/* ---------- Share ---------- */
const chip = (list) => `<sc-for list="{{${list}}}" as="c" hint-placeholder-count="4">
        <button role="radio" aria-checked="{{c.checked}}" onClick="{{c.pick}}" class="chip press" style="height: 40px; border-radius: 20px; padding: 0 14px; font-weight: 600; font-size: 13.5px; white-space: nowrap; background: {{c.bg}}; color: {{c.fg}}">{{c.label}}</button>
      </sc-for>`;
const SHARE = screen('{{rootClass}}', `  <div aria-hidden="true" style="position: absolute; left: 22px; right: 22px; top: 52px">
    <p class="ttl" style="margin: 0; font-size: 28px">Scan 6 Oct, 09:12</p>
    <div style="display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; margin-top: 24px">
      <span style="position: relative; display: block; height: 102px">${thumb('bill', 1)}</span><span style="position: relative; display: block; height: 102px">${thumb('letter', 1)}</span><span style="position: relative; display: block; height: 102px">${thumb('letter', 1)}</span>
    </div>
  </div>
  <a href="Document.dc.html" aria-label="Close" class="scrim" style="position: absolute; inset: 0; background: var(--scrim)"></a>
  <section aria-label="Share" class="glass sheet sheetup" style="position: absolute; left: 0; right: 0; bottom: 0; top: 112px; border-radius: 30px 30px 0 0; border-bottom: 0; padding: 12px 20px 24px; box-sizing: border-box; display: flex; flex-direction: column">
    <span aria-hidden="true" style="align-self: center; width: 40px; height: 5px; border-radius: 3px; background: var(--hair)"></span>
    <div style="display: flex; align-items: flex-start; justify-content: space-between; margin-top: 10px">
      <div><h1 class="ttl" style="margin: 0; font-size: 24px">Share</h1><p class="num" style="margin: 2px 0 0; font-size: 13px; color: var(--ink3)">{{fileName}}</p></div>
      <a href="Document.dc.html" aria-label="Close share" class="press" style="width: 44px; height: 44px; margin-right: -10px; display: flex; align-items: center; justify-content: center; color: var(--ink2)">${ic('x', 22, 2)}</a>
    </div>
    <h2 style="margin: 16px 0 8px; font-size: 13px; font-weight: 600; color: var(--ink3)">Format</h2>
    <div role="radiogroup" aria-label="Format" style="display: flex; gap: 8px; flex-wrap: wrap">
      ${chip('formats')}
    </div>
    <sc-if value="{{showSizes}}" hint-placeholder-val="{{ true }}">
      <h2 style="margin: 16px 0 8px; font-size: 13px; font-weight: 600; color: var(--ink3)">Size</h2>
      <div role="radiogroup" aria-label="Size" style="display: flex; gap: 8px; flex-wrap: wrap">
        ${chip('sizes')}
      </div>
    </sc-if>
    <div style="margin-top: 14px; border-radius: 18px; background: var(--card); border: 1px solid var(--hair); padding: 12px 16px; display: flex; align-items: center; gap: 14px">
      <div style="flex: 1; min-width: 0; overflow: hidden"><p class="num ttl" style="margin: 0; font-size: 22px; animation: {{estAnim}}">{{est}}</p><p style="margin: 2px 0 0; font-size: 12.5px; color: var(--ink3)">{{estNote}}</p></div>
      <span aria-hidden="true" style="width: 96px; height: 6px; border-radius: 3px; background: var(--hair); overflow: hidden; display: block"><span style="display: block; height: 100%; width: {{estPct}}; background: var(--ink2); transition: width .45s cubic-bezier(.2,.9,.3,1)"></span></span>
    </div>
    <sc-if value="{{isPdf}}" hint-placeholder-val="{{ true }}">
      <div style="display: flex; align-items: center; justify-content: space-between; min-height: 52px; margin-top: 4px">
        <span><span style="display: block; font-size: 15px; font-weight: 600">Searchable text</span><span style="display: block; font-size: 12.5px; color: var(--ink3)">Hidden text layer from OCR</span></span>
        <button role="switch" aria-checked="{{ocrOn}}" aria-label="Searchable text" onClick="{{toggleOcr}}" class="track" style="position: relative; width: 50px; height: 30px; border-radius: 15px; background: {{ocrTrack}}; flex: none"><span class="knob" style="position: absolute; top: 3px; left: {{ocrKnob}}; width: 24px; height: 24px; border-radius: 12px; background: #FFFFFF; box-shadow: 0 1px 3px rgba(0,0,0,.3)"></span></button>
      </div>
    </sc-if>
    <div style="display: flex; gap: 10px; margin-top: auto">
      <button class="press" style="flex: 1; height: 50px; border-radius: 18px; background: var(--field); display: flex; align-items: center; justify-content: center; gap: 8px; font-weight: 600; font-size: 14.5px">${ic('save', 19, 1.9)}Save to device</button>
      <button class="press" style="flex: 1; height: 50px; border-radius: 18px; background: var(--field); display: flex; align-items: center; justify-content: center; gap: 8px; font-weight: 600; font-size: 14.5px">${ic('print', 19, 1.8)}Print</button>
    </div>
    <button class="press" style="margin-top: 10px; height: 56px; border-radius: 22px; background: var(--acc); color: var(--accink); display: flex; align-items: center; justify-content: center; gap: 8px; font-weight: 700; font-size: 16px; box-shadow: 0 12px 24px -12px var(--orbglow)">${ic('share', 20, 2)}Share to an app</button>
    <p style="margin: 12px 0 0; display: flex; align-items: center; justify-content: center; gap: 6px; font-size: 12.5px; color: var(--ink3)">${ic('shield', 15, 1.8)}Nothing leaves your phone except through the app you pick.</p>
  </section>`);
const SHARE_LOGIC = `class Component extends DCLogic {
  constructor(props) {
    super(props);
    this.state = { fmt: 0, size: 0, ocr: true, e: 0 };
  }
  renderVals() {
    ${ROOTVALS}
    ${ALT}
    const s = this.state;
    const formats = ['PDF', 'Images', 'ZIP', 'Text', 'Long image'];
    const ext = ['pdf', 'jpg', 'zip', 'txt', 'jpg'];
    const sizes = ['Original', 'Under 1 MB', 'Under 500 KB', 'Under 200 KB'];
    const est = ['1.9 MB', '0.94 MB', '468 KB', '186 KB'];
    const notes = ['300 dpi · color', '200 dpi · color', '150 dpi · grayscale', '150 dpi · black and white'];
    const pct = ['100%', '50%', '24%', '10%'];
    const pill = (on) => ({ bg: on ? 'var(--ink)' : 'var(--field)', fg: on ? 'var(--paper)' : 'var(--ink2)', checked: on ? 'true' : 'false' });
    const isText = s.fmt === 3;
    const files = s.fmt === 1 ? ' · 3 JPG files' : s.fmt === 2 ? ' · 3 JPG files in one ZIP' : s.fmt === 4 ? ' · one tall JPG' : '';
    return {
      rootClass,
      fileName: 'Scan 6 Oct, 09.12.' + ext[s.fmt],
      formats: formats.map((label, i) => Object.assign({ label, pick: () => { if (s.fmt !== i) this.setState({ fmt: i, e: s.e + 1 }); } }, pill(s.fmt === i))),
      sizes: sizes.map((label, i) => Object.assign({ label, pick: () => { if (s.size !== i) this.setState({ size: i, e: s.e + 1 }); } }, pill(s.size === i))),
      showSizes: !isText,
      isPdf: s.fmt === 0,
      est: isText ? '4 KB' : est[s.size],
      estAnim: alt(s.e, 'osTickA', 'osTickB', ' .32s ease-out both'),
      estNote: isText ? 'Plain text in reading order' : 'Estimated · ' + notes[s.size] + files,
      estPct: isText ? '3%' : pct[s.size],
      ocrOn: s.ocr ? 'true' : 'false',
      ocrTrack: s.ocr ? 'var(--acc)' : 'var(--hair)',
      ocrKnob: s.ocr ? '23px' : '3px',
      toggleOcr: () => this.setState({ ocr: !s.ocr })
    };
  }
}`;

/* ---------- Search ---------- */
const result = (k, title, meta, snippet, i) => `<a href="Document.dc.html" class="press enter" style="display: flex; gap: 14px; align-items: flex-start; padding: 12px 0; border-top: 1px solid var(--hair); ${dl(.12 + i * .07)}">
          <span style="position: relative; display: block; width: 44px; height: 58px; flex: none">${thumb(k, 1)}</span>
          <span style="flex: 1; min-width: 0"><span style="display: block; font-weight: 600; font-size: 15.5px">${title}</span><span class="num" style="display: block; font-size: 12.5px; color: var(--ink3); margin-top: 2px">${meta}</span>${snippet ? `<span style="display: block; font-size: 13.5px; line-height: 1.5; color: var(--ink2); margin-top: 6px">${snippet}</span>` : ''}</span>
        </a>`;
const SEARCH = screen('{{rootClass}}', `  <div style="position: absolute; left: 12px; right: 18px; top: 44px; display: flex; align-items: center; gap: 6px">
    <a href="Main.dc.html" aria-label="Back to library" class="press" style="width: 44px; height: 44px; flex: none; display: flex; align-items: center; justify-content: center">${ic('back', 24, 2)}</a>
    <label class="enter" style="flex: 1; height: 48px; border-radius: 16px; background: var(--field); display: flex; align-items: center; gap: 10px; padding: 0 14px; color: var(--ink3)">${ic('search', 20, 1.9)}<span style="position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0 0 0 0)">Search</span><input type="search" value="city power" style="flex: 1; min-width: 0; border: 0; outline: 0; background: transparent; font: inherit; font-size: 16px; color: var(--ink); caret-color: var(--acc)"></label>
  </div>
  <div role="radiogroup" aria-label="Search in" class="enter" style="position: absolute; left: 22px; right: 22px; top: 108px; display: flex; gap: 8px; ${dl(.05)}">
    <sc-for list="{{scopes}}" as="c" hint-placeholder-count="3">
      <button role="radio" aria-checked="{{c.checked}}" onClick="{{c.pick}}" class="chip press" style="height: 36px; border-radius: 18px; padding: 0 14px; font-weight: 600; font-size: 13.5px; background: {{c.bg}}; color: {{c.fg}}">{{c.label}}</button>
    </sc-for>
  </div>
  <div style="position: absolute; left: 22px; right: 22px; top: 162px; display: flex; flex-direction: column; animation: {{grpAnim}}">
    <p class="num" style="margin: 0 0 6px; font-size: 12.5px; color: var(--ink3)">{{count}}</p>
    <sc-if value="{{showTitles}}" hint-placeholder-val="{{ true }}">
      <section aria-label="In titles">
        <h2 style="margin: 8px 0 4px; font-size: 13px; font-weight: 600; color: var(--ink3)">In titles</h2>
        ${result('bill', '<mark>City Power</mark> statement · August', '2 pages · 6 Sep', '', 0)}
      </section>
    </sc-if>
    <sc-if value="{{showText}}" hint-placeholder-val="{{ true }}">
      <section aria-label="In text">
        <h2 style="margin: 16px 0 4px; font-size: 13px; font-weight: 600; color: var(--ink3)">In text</h2>
        ${result('bill', 'Scan 6 Oct, 09:12', 'Page 1 · today', '…statement from <mark>City Power</mark> &amp; Water for September. Amount due $84.20…', 1)}
        ${result('letter', 'Apartment lease', 'Page 7 · Mon', '…utilities, including <mark>city power</mark> and water, are paid by the tenant…', 2)}
        ${result('letter', 'Moving checklist', 'Page 1 · 28 Sep', '…call <mark>City Power</mark> to move the account to the new address…', 3)}
      </section>
    </sc-if>
  </div>`);
const SEARCH_LOGIC = `class Component extends DCLogic {
  constructor(props) {
    super(props);
    this.state = { scope: 0, g: 0 };
  }
  renderVals() {
    ${ROOTVALS}
    ${ALT}
    const s = this.state;
    const pill = (on) => ({ bg: on ? 'var(--ink)' : 'var(--field)', fg: on ? 'var(--paper)' : 'var(--ink2)', checked: on ? 'true' : 'false' });
    const counts = ['4 results · titles and text', '1 result in titles', '3 results in text'];
    return {
      rootClass,
      scopes: ['All', 'Titles', 'Text'].map((label, i) => Object.assign({ label, pick: () => { if (s.scope !== i) this.setState({ scope: i, g: s.g + 1 }); } }, pill(s.scope === i))),
      grpAnim: alt(s.g, 'osFadeA', 'osFadeB', ' .35s ease both'),
      showTitles: s.scope !== 2,
      showText: s.scope !== 1,
      count: counts[s.scope]
    };
  }
}`;

/* ---------- Settings ---------- */
const row = (label, sub, control, first) => `<div style="display: flex; align-items: center; gap: 12px; min-height: 58px; padding: 8px 16px; box-sizing: border-box; border-top: ${first ? '0' : '1px solid var(--hair)'}"><span style="flex: 1; min-width: 0"><span style="display: block; font-size: 15px; font-weight: 600">${label}</span>${sub ? `<span style="display: block; font-size: 12.5px; color: var(--ink3); margin-top: 1px">${sub}</span>` : ''}</span>${control}</div>`;
const valueCtl = (v) => `<span style="display: flex; align-items: center; gap: 4px; font-size: 14px; color: var(--ink3)">${v}${ic('chev', 18, 2)}</span>`;
const sw = (k, label) => `<button role="switch" aria-checked="{{${k}On}}" aria-label="${label}" onClick="{{${k}Toggle}}" class="track" style="position: relative; width: 50px; height: 30px; border-radius: 15px; background: {{${k}Track}}; flex: none"><span class="knob" style="position: absolute; top: 3px; left: {{${k}Knob}}; width: 24px; height: 24px; border-radius: 12px; background: #FFFFFF; box-shadow: 0 1px 3px rgba(0,0,0,.3)"></span></button>`;
const seg = (list, label) => `<div role="radiogroup" aria-label="${label}" style="display: flex; gap: 4px; padding: 3px; border-radius: 14px; background: var(--field)"><sc-for list="{{${list}}}" as="c" hint-placeholder-count="3"><button role="radio" aria-checked="{{c.checked}}" onClick="{{c.pick}}" class="chip" style="height: 34px; padding: 0 12px; border-radius: 11px; font-weight: 600; font-size: 13px; background: {{c.bg}}; color: {{c.fg}}; box-shadow: {{c.sh}}">{{c.label}}</button></sc-for></div>`;
const group = (title, rows, i) => `<section aria-label="${title}" class="enter" style="${dl(.06 + i * .06)}"><h2 style="margin: 22px 4px 8px; font-size: 13px; font-weight: 600; color: var(--ink3)">${title}</h2><div style="background: var(--card); border: 1px solid var(--hair); border-radius: 20px; overflow: hidden">${rows.join('')}</div></section>`;
const SETTINGS = screen('{{rootClass}}', `  <div style="position: absolute; inset: 0; overflow-y: auto; padding: 56px 18px 150px; box-sizing: border-box">
    <h1 class="ttl enter" style="margin: 0 4px; font-size: 36px; line-height: 1.1">Settings</h1>
    ${group('Scanning', [row('Auto-capture', 'Captures when the page is steady and sharp', sw('auto', 'Auto-capture'), true), row('Shutter sound', 'Always on where the law requires it', sw('sound', 'Shutter sound')), row('Default filter', '', valueCtl('Auto')), row('Page size', '', valueCtl('Match the paper'))], 0)}
    ${group('Text recognition', [row('Languages', 'From your phone: English', valueCtl('1'), true), row('Add a language', 'Cyrillic, Greek, Arabic, Devanagari, Chinese, Japanese, Korean', `<span style="color: var(--ink3); display: flex">${ic('plus', 20, 2)}</span>`)], 1)}
    ${group('Appearance', [`<div style="padding: 12px 16px; display: flex; flex-direction: column; gap: 10px"><span style="font-size: 15px; font-weight: 600">Theme</span>${seg('themes', 'Theme')}</div>`, `<div style="padding: 12px 16px; display: flex; flex-direction: column; gap: 10px; border-top: 1px solid var(--hair)"><span><span style="display: block; font-size: 15px; font-weight: 600">Glass</span><span style="display: block; font-size: 12.5px; color: var(--ink3)">Frosted uses no blur and saves battery</span></span>${seg('glasses', 'Glass')}</div>`], 2)}
    ${group('Privacy', [row('What left this device', '1 download this month · Devanagari text pack, 11.2 MB', valueCtl(''), true), row('Network', 'Nothing is sent unless you ask', `<span style="color: var(--ink3); display: flex">${ic('shield', 20, 1.8)}</span>`)], 3)}
    ${group('About', [row('OpenScanner 1.0', 'Free and open source · AGPL-3.0', valueCtl(''), true)], 4)}
  </div>
${dock('set')}`);
const SETTINGS_LOGIC = `class Component extends DCLogic {
  constructor(props) {
    super(props);
    this.state = { auto: true, sound: true, theme: 'system', glass: null };
  }
  renderVals() {
    const s = this.state;
    const theme = s.theme === 'system' ? (this.props.theme ?? 'dark') : s.theme;
    const glass = s.glass ?? this.props.glass ?? 'full';
    const rootClass = 'os' + (theme === 'light' ? ' light' : '') + (glass === 'frosted' ? ' frosted' : glass === 'reduced' ? ' reduced' : '');
    const pill = (on) => ({ bg: on ? 'var(--paper)' : 'transparent', fg: on ? 'var(--ink)' : 'var(--ink3)', sh: on ? '0 1px 3px rgba(0,0,0,.18)' : 'none', checked: on ? 'true' : 'false' });
    const toggle = (k) => ({
      [k + 'On']: s[k] ? 'true' : 'false',
      [k + 'Track']: s[k] ? 'var(--acc)' : 'var(--hair)',
      [k + 'Knob']: s[k] ? '23px' : '3px',
      [k + 'Toggle']: () => this.setState({ [k]: !s[k] })
    });
    return Object.assign({
      rootClass,
      themes: [['system', 'System'], ['dark', 'Dark'], ['light', 'Light']].map(([id, label]) => Object.assign({ label, pick: () => this.setState({ theme: id }) }, pill(s.theme === id))),
      glasses: [['full', 'Full'], ['reduced', 'Reduced'], ['frosted', 'Frosted']].map(([id, label]) => Object.assign({ label, pick: () => this.setState({ glass: id }) }, pill(glass === id)))
    }, toggle('auto'), toggle('sound'));
  }
}`;

/* ---------- write screens (dark + light) ---------- */
const LINKED = ['Main', 'Review', 'Document', 'Share', 'Search', 'Settings'];
function lightify(src) {
  let s = src.replace('"theme":{"editor":"enum","options":["dark","light"],"default":"dark"}', '"theme":{"editor":"enum","options":["dark","light"],"default":"light"}').replace(/this\.props\.theme \?\? 'dark'/g, "this.props.theme ?? 'light'");
  LINKED.forEach(n => { s = s.split(`href="${n}.dc.html"`).join(`href="${n}Light.dc.html"`) });
  return s;
}
const SCREENS = [
  ['Main', 'Library', MAIN, MAIN_LOGIC],
  ['Review', 'Review', REVIEW, REVIEW_LOGIC],
  ['Document', 'Document', DOCUMENT, DOCUMENT_LOGIC],
  ['Share', 'Share', SHARE, SHARE_LOGIC],
  ['Search', 'Search', SEARCH, SEARCH_LOGIC],
  ['Settings', 'Settings', SETTINGS, SETTINGS_LOGIC]
];
if (require.main === module) {
  for (const [name, title, body, logic] of SCREENS) {
    const dark = file(`OpenScanner · ${title}`, body, logic, PROPS());
    fs.writeFileSync(path.join(OUT, name + '.dc.html'), dark);
    fs.writeFileSync(path.join(OUT, name + 'Light.dc.html'), lightify(dark).replace(`<title>OpenScanner · ${title}</title>`, `<title>OpenScanner · ${title} (light)</title>`));
  }
  fs.writeFileSync(path.join(OUT, 'Camera.dc.html'), file('OpenScanner · Camera', CAMERA, CAMERA_LOGIC, '{"$preview":{"width":390,"height":844}}', { css: CAMCSS }));
  console.log('screens written');
}
module.exports = { paperSvg, thumb, sceneSvg, ic, CSS, CAMCSS, FONT, TEXTURE, file, OUT };
