// Generates the Quiet glass design-system board (1440 wide) for the OpenScanner canvas.
const fs = require('fs'), path = require('path');
const { paperSvg, thumb, ic, CSS, FONT, file } = require('./gen.js');
const OUT = path.join(__dirname, '..');
const H = 4400;

const card = 'border-radius: 24px; background: var(--card); border: 1px solid var(--hair)';
const h2 = (t, n) => `<div style="display: flex; align-items: baseline; gap: 16px"><span class="num" style="font-size: 13px; font-weight: 600; color: var(--ink3); letter-spacing: .06em">${n}</span><h2 class="ttl" style="margin: 0; font-size: 34px">${t}</h2></div>`;
const label = (t) => `<span style="font-size: 12px; font-weight: 600; letter-spacing: .05em; text-transform: uppercase; color: var(--ink3)">${t}</span>`;

const DARK = [['Paper', '#161412'], ['Ink', '#F5F0E8'], ['Ink 2', 'ink · 80%'], ['Ink 3', 'ink · 58%'], ['Accent', '#F2B13A'], ['On accent', '#2A1A00'], ['Hairline', 'white · 9%'], ['Field', 'white · 6%']];
const LIGHT = [['Paper', '#F3EFE7'], ['Ink', '#221C14'], ['Ink 2', '#4B4234'], ['Ink 3', '#6B6152'], ['Accent', '#955A09'], ['On accent', '#FFFFFF'], ['Hairline', 'ink · 10%'], ['Field', 'ink · 5%']];
const VAR = ['--paper', '--ink', '--ink2', '--ink3', '--acc', '--accink', '--hair', '--field'];
const palette = (cls, title, list, note) => `<div class="${cls}" style="flex: 1; min-width: 0; border-radius: 28px; padding: 28px; background: var(--paper); color: var(--ink); border: 1px solid var(--hair); display: flex; flex-direction: column; gap: 20px">
        <div style="display: flex; justify-content: space-between; align-items: baseline"><h3 class="ttl" style="margin: 0; font-size: 22px">${title}</h3><span style="font-size: 13px; color: var(--ink3)">${note}</span></div>
        <div style="display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 14px">
          ${list.map(([n, h], i) => `<div style="display: flex; flex-direction: column; gap: 8px"><span style="display: block; height: 64px; border-radius: 14px; background: var(${VAR[i]}); border: 1px solid var(--hair)"></span><span style="font-size: 13.5px; font-weight: 600">${n}</span><span class="num" style="font-size: 12px; color: var(--ink3)">${h}</span></div>`).join('')}
        </div>
        <div style="display: flex; align-items: center; gap: 12px; padding-top: 4px">
          <span style="height: 48px; border-radius: 24px; padding: 0 22px; background: var(--acc); color: var(--accink); display: flex; align-items: center; font-weight: 700; font-size: 15px">Save · 3 pp</span>
          <span style="height: 48px; border-radius: 18px; padding: 0 18px; background: var(--field); display: flex; align-items: center; font-weight: 600; font-size: 14.5px">Save to device</span>
          <span style="font-size: 14.5px; color: var(--ink2)">Body text on paper</span>
        </div>
      </div>`;

const TYPE = [
  ['Display', '36 / 40', '700', '118%', '−0.02em', 'Library', 'font-size: 36px; line-height: 40px; font-weight: 700; font-stretch: 118%; letter-spacing: -.02em'],
  ['Title', '28 / 32', '700', '118%', '−0.02em', 'Scan 6 Oct, 09:12', 'font-size: 28px; line-height: 32px; font-weight: 700; font-stretch: 118%; letter-spacing: -.02em'],
  ['Headline', '22 / 26', '700', '118%', '−0.02em', 'Review', 'font-size: 22px; line-height: 26px; font-weight: 700; font-stretch: 118%; letter-spacing: -.02em'],
  ['Body', '15 / 22', '500', '100%', '0', 'Captures when the page is steady and sharp', 'font-size: 15px; line-height: 22px; font-weight: 500'],
  ['Label', '13 / 18', '600', '100%', '0', 'Today', 'font-size: 13px; line-height: 18px; font-weight: 600; color: var(--ink3)'],
  ['Caption', '12.5 / 17', '500', '100%', '0', '3 pp · 09:12', 'font-size: 12.5px; line-height: 17px; font-weight: 500; color: var(--ink3)'],
  ['Numbers', 'any', 'any', 'any', '0', '214 docs · 1.9 MB · 09:12', 'font-size: 15px; font-weight: 600; font-variant-numeric: tabular-nums']
];

const tier = (name, cls, spec, when) => `<div style="flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 14px">
        <div class="os ${cls}" style="position: relative; height: 220px; border-radius: 24px; overflow: hidden; background: var(--paper)">
          <div style="position: absolute; left: 24px; top: 20px; display: flex; gap: 14px">
            <span style="position: relative; display: block; width: 92px; height: 120px">${thumb('bill', 3)}</span><span style="position: relative; display: block; width: 92px; height: 120px">${thumb('receipt', 1)}</span><span style="position: relative; display: block; width: 92px; height: 120px">${thumb('letter', 1)}</span>
          </div>
          <div class="glass" style="position: absolute; left: 22px; right: 22px; bottom: 22px; height: 74px; border-radius: 37px; display: flex; align-items: center; justify-content: center; font-weight: 600; font-size: 15px">${name}</div>
        </div>
        <span style="font-size: 14px; font-weight: 600">${spec}</span>
        <span style="font-size: 13.5px; color: var(--ink3); line-height: 1.5">${when}</span>
      </div>`;

const MOTION = [
  ['Press', 'Scale to 0.96, 220 ms, ease-out', 'None (ContextClick on long-press menus)'],
  ['Edges found', 'Overlay fades in, 120 ms', 'SegmentTick'],
  ['Edge lock', 'Stroke pulse; spring stiffness 400, damping 0.7', 'Confirm'],
  ['Auto-capture', 'Ring fills while the page holds still, about 0.6 s', 'None until capture'],
  ['Capture', 'White flash 140 ms; page flies to the tray, spring 300 / 0.8', 'Confirm (heavy)'],
  ['Page lands', 'Tray bumps to 1.14 and settles; counter ticks', 'SegmentTick'],
  ['Develop', 'Light bar sweeps the page, 500 ms', 'None'],
  ['Sheet and dock', 'Rise 14 px with fade, 600 ms; predictive back follows the finger', 'GestureEnd on release'],
  ['Reduce motion', 'Every movement becomes a 150 ms cross-fade; the ring and sweep are removed', 'Unchanged']
];
const MOMENTS = [
  ['Edge lock', 'Edges search, then snap to the page with a click. The ring around the shutter fills while the page holds still, then it captures.'],
  ['Into the stack', 'The captured page shrinks into the tray at the bottom left and the counter ticks. Nobody wonders whether it worked.'],
  ['Develop', 'After capture, a bar of light passes over the photo and leaves the page flat, white and sharp, like a print coming up in the tray.'],
  ['Stack peek', 'Press and hold a document in the library to fan its pages without opening it.']
];
const ANDROID = [
  'Glass is Haze 2.0.1 (<code>haze-blur</code>) behind an in-house <code>GlassSurface</code>, on at most four surfaces per screen: dock, Scan orb, resume card or toast, sheet.',
  'Three tiers (ADR-0011): Full on Android 13+, Reduced on Android 12, Frosted below Android 12, in battery saver, with reduced transparency, on 3 GB devices, and over the camera. The Glass setting (FR-UX-018) can lower the tier, never raise it.',
  'Camera controls always use the frosted tint, never a live blur over the viewfinder.',
  'Paper is one pre-baked 256 px tile drawn with an <code>ImageShader</code> in its own static layer. It never animates and never recomposes.',
  'Mona Sans ships as a bundled variable TTF in both flavors (downloadable fonts need Google Play services). Titles set <code>wdth</code> 118; numbers use <code>tnum</code>.',
  'All signature motion runs in the draw phase (<code>graphicsLayer</code>, <code>drawWithCache</code>). Springs come from Material 3 Expressive <code>MotionScheme</code> (opt-in).',
  'Text over glass keeps 4.5:1 contrast; if a background would break it, the surface falls back to Frosted.'
];

const comp = (title, inner, w) => `<div style="${card}; padding: 24px; display: flex; flex-direction: column; gap: 16px${w ? '; ' + w : ''}">${label(title)}${inner}</div>`;
const BODY = `<div class="{{rootClass}}" style="width: 1440px; height: ${H}px; box-sizing: border-box; position: relative; overflow: hidden; background: var(--paper); color: var(--ink); font-family: 'Mona Sans', system-ui, sans-serif">
  <div style="padding: 96px 96px 0; display: flex; flex-direction: column; gap: 88px">
    <header style="display: flex; flex-direction: column; gap: 18px">
      <span style="font-size: 14px; font-weight: 600; color: var(--ink3)">OpenScanner design system · v1.0 Scanner MVP · 6 Oct 2026</span>
      <h1 class="ttl" style="margin: 0; font-size: 96px; line-height: 1">Quiet glass</h1>
      <p style="margin: 0; max-width: 62ch; font-size: 19px; line-height: 1.55; color: var(--ink2)">Warm paper, real documents and a little frosted glass for the things that float. One saffron accent per screen. Mona Sans throughout, wide for titles.</p>
      <div style="display: grid; grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 16px; margin-top: 18px">
        ${[['Glass only on what floats', 'The dock, the Scan orb, sheets and toasts. Everything else sits flat on the paper.'], ['Documents are the hero', 'Real page thumbnails everywhere; multi-page documents show as stacks.'], ['One accent moment per screen', 'The Scan orb, the detection edge, or the primary action. Never all three.'], ['Paper at a whisper', 'A pre-baked texture with soft light falloff. It never animates.'], ['Tactile, never loud', 'Springs and haptics confirm what happened; no glow on ordinary controls.']].map(([t, d]) => `<div style="${card}; padding: 20px; display: flex; flex-direction: column; gap: 8px"><span style="font-size: 16px; font-weight: 700">${t}</span><span style="font-size: 14px; line-height: 1.5; color: var(--ink3)">${d}</span></div>`).join('')}
      </div>
    </header>

    <section style="display: flex; flex-direction: column; gap: 28px">
      ${h2('Color: Saffron', '01')}
      <div style="display: flex; gap: 24px">
        ${palette('os', 'Dark', DARK, 'Warm graphite card stock')}
        ${palette('os light', 'Light', LIGHT, 'Warm off-white paper')}
      </div>
      <p style="margin: 0; font-size: 15px; color: var(--ink3); max-width: 90ch">Ink on paper is about 16:1 in dark and 15:1 in light. The dark accent on paper is about 9.6:1. The light accent is darkened to #955A09 so text in it reaches 4.8:1. The camera always uses the dark accent.</p>
    </section>

    <section style="display: flex; flex-direction: column; gap: 28px">
      ${h2('Type: Mona Sans', '02')}
      <div style="${card}; overflow: hidden">
        ${TYPE.map(([role, size, wt, wd, tr, sample, st], i) => `<div style="display: grid; grid-template-columns: 160px 300px minmax(0, 1fr); align-items: center; gap: 24px; padding: 18px 28px; ${i ? 'border-top: 1px solid var(--hair)' : ''}">
          <span style="font-size: 15px; font-weight: 700">${role}</span>
          <span class="num" style="font-size: 13px; color: var(--ink3)">${size} · weight ${wt} · width ${wd} · ${tr}</span>
          <span style="${st}">${sample}</span>
        </div>`).join('')}
      </div>
    </section>

    <section style="display: flex; flex-direction: column; gap: 28px">
      ${h2('Materials: paper and three glass tiers', '03')}
      <div style="display: flex; gap: 24px">
        ${tier('Full', '', 'Full · blur 22 dp with progressive edge, saturation 1.5, light rim', 'Default on Android 13+ with normal transparency settings.')}
        ${tier('Reduced', 'reduced', 'Reduced · uniform blur, no progressive edge', 'Android 12, or when the Glass setting is Reduced.')}
        ${tier('Frosted', 'frosted', 'Frosted · no blur, 95% tint', 'Below Android 12, battery saver, reduced transparency, 3 GB devices, and the camera controls.')}
      </div>
    </section>

    <section style="display: flex; flex-direction: column; gap: 28px">
      ${h2('Components', '04')}
      <div style="display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 24px">
        ${comp('Dock and Scan orb', `<div style="position: relative; height: 120px">
          <div class="glass dock" style="position: absolute; left: 20px; right: 20px; bottom: 16px; height: 74px; border-radius: 37px; display: flex; align-items: center; justify-content: space-between; padding: 0 22px; box-sizing: border-box"><span style="display: flex; flex-direction: column; align-items: center; gap: 4px">${ic('lib', 23, 1.8)}<span style="font-size: 10.5px; font-weight: 600">Library</span></span><span style="display: flex; flex-direction: column; align-items: center; gap: 4px; color: var(--ink3)">${ic('set', 23, 1.8)}<span style="font-size: 10.5px; font-weight: 600">Settings</span></span></div>
          <span class="orb" style="position: absolute; left: calc(50% - 38px); bottom: 15px; width: 76px; height: 76px; border-radius: 38px; display: flex; align-items: center; justify-content: center; box-sizing: border-box">${ic('scan', 30, 1.9)}</span>
        </div><span style="font-size: 13.5px; color: var(--ink3); line-height: 1.5">The orb sits in a round cut-out. Three stops only: Library, Scan, Settings.</span>`)}
        ${comp('Buttons', `<div style="display: flex; flex-wrap: wrap; gap: 12px; align-items: center">
          <span style="height: 54px; border-radius: 27px; padding: 0 24px; background: var(--acc); color: var(--accink); display: flex; align-items: center; gap: 6px; font-weight: 700; font-size: 15.5px">Save<span class="num" style="font-weight: 600; opacity: .8">3 pp</span></span>
          <span style="height: 50px; border-radius: 18px; padding: 0 18px; background: var(--field); display: flex; align-items: center; gap: 8px; font-weight: 600; font-size: 14.5px">${ic('save', 19, 1.9)}Save to device</span>
          <span class="glass" style="height: 46px; border-radius: 23px; padding: 0 18px; display: flex; align-items: center; font-weight: 700; font-size: 15px">Done</span>
          <span style="font-weight: 600; font-size: 14px; color: var(--ink2); padding: 0 6px">Reset</span>
        </div><span style="font-size: 13.5px; color: var(--ink3); line-height: 1.5">One accent button per screen. Secondary actions use the field fill; glass only when the button floats.</span>`)}
        ${comp('Chips, switch and segmented', `<div style="display: flex; flex-wrap: wrap; gap: 8px">
          <span style="height: 40px; border-radius: 20px; padding: 0 14px; display: flex; align-items: center; font-weight: 600; font-size: 13.5px; background: var(--ink); color: var(--paper)">Under 1 MB</span>
          <span style="height: 40px; border-radius: 20px; padding: 0 14px; display: flex; align-items: center; font-weight: 600; font-size: 13.5px; background: var(--field); color: var(--ink2)">Under 500 KB</span>
          <span style="position: relative; width: 50px; height: 30px; border-radius: 15px; background: var(--acc); align-self: center"><span style="position: absolute; top: 3px; left: 23px; width: 24px; height: 24px; border-radius: 12px; background: #FFFFFF"></span></span>
          <span style="position: relative; width: 50px; height: 30px; border-radius: 15px; background: var(--hair); align-self: center"><span style="position: absolute; top: 3px; left: 3px; width: 24px; height: 24px; border-radius: 12px; background: #FFFFFF"></span></span>
        </div>
        <div style="display: flex; gap: 4px; padding: 3px; border-radius: 14px; background: var(--field); align-self: flex-start"><span style="height: 34px; padding: 0 12px; border-radius: 11px; display: flex; align-items: center; font-weight: 600; font-size: 13px; background: var(--paper)">Full</span><span style="height: 34px; padding: 0 12px; border-radius: 11px; display: flex; align-items: center; font-weight: 600; font-size: 13px; color: var(--ink3)">Reduced</span><span style="height: 34px; padding: 0 12px; border-radius: 11px; display: flex; align-items: center; font-weight: 600; font-size: 13px; color: var(--ink3)">Frosted</span></div>
        <span style="font-size: 13.5px; color: var(--ink3); line-height: 1.5">Selected chips invert to ink; switches are the accent moment on Settings.</span>`)}
        ${comp('Document card', `<div style="display: flex; gap: 20px"><div style="width: 150px; display: flex; flex-direction: column; gap: 10px"><span style="position: relative; display: block; height: 186px">${thumb('bill', 3)}</span><span><span style="display: block; font-weight: 600; font-size: 15px">Scan 6 Oct, 09:12</span><span class="num" style="display: block; font-size: 12.5px; color: var(--ink3)">3 pp · 09:12</span></span></div><div style="width: 150px; display: flex; flex-direction: column; gap: 10px"><span style="position: relative; display: block; height: 186px">${thumb('id', 1)}</span><span><span style="display: block; font-weight: 600; font-size: 15px">Driving licence</span><span class="num" style="display: block; font-size: 12.5px; color: var(--ink3)">1 p · Sun</span></span></div></div><span style="font-size: 13.5px; color: var(--ink3); line-height: 1.5">The first page is the thumbnail. Two or more pages add sheets behind it.</span>`)}
        ${comp('Field and list row', `<div style="height: 48px; border-radius: 16px; background: var(--field); display: flex; align-items: center; gap: 10px; padding: 0 16px; color: var(--ink3); font-size: 15px">${ic('search', 20, 1.9)}Search text in 214 documents</div>
        <div style="border-radius: 20px; background: var(--card); border: 1px solid var(--hair)"><div style="display: flex; align-items: center; gap: 12px; min-height: 58px; padding: 8px 16px"><span style="flex: 1"><span style="display: block; font-size: 15px; font-weight: 600">Default filter</span></span><span style="display: flex; align-items: center; gap: 4px; font-size: 14px; color: var(--ink3)">Auto${ic('chev', 18, 2)}</span></div></div>`)}
        ${comp('Toast', `<div class="glass" style="height: 52px; border-radius: 18px; display: flex; align-items: center; justify-content: space-between; padding: 0 8px 0 16px; font-size: 14px; font-weight: 600">Moved to trash<span style="display: flex; align-items: center; gap: 6px; padding: 0 12px; font-weight: 700">${ic('undo', 16, 2)}Undo</span></div><span style="font-size: 13.5px; color: var(--ink3); line-height: 1.5">Undo instead of confirmation dialogs. Toasts float, so they are glass.</span>`)}
      </div>
    </section>

    <section style="display: flex; flex-direction: column; gap: 28px">
      ${h2('Motion and haptics', '05')}
      <div style="${card}; overflow: hidden">
        <div style="display: grid; grid-template-columns: 220px minmax(0, 1fr) 320px; gap: 24px; padding: 14px 28px; font-size: 12px; font-weight: 600; letter-spacing: .05em; text-transform: uppercase; color: var(--ink3)"><span>Moment</span><span>Motion</span><span>Haptic (Compose)</span></div>
        ${MOTION.map(([m, mo, hp]) => `<div style="display: grid; grid-template-columns: 220px minmax(0, 1fr) 320px; gap: 24px; padding: 14px 28px; border-top: 1px solid var(--hair); font-size: 15px"><span style="font-weight: 700">${m}</span><span style="color: var(--ink2)">${mo}</span><span class="num" style="color: var(--ink2)">${hp}</span></div>`).join('')}
      </div>
      <div style="display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 16px">
        ${MOMENTS.map(([t, d]) => `<div style="${card}; padding: 20px; display: flex; flex-direction: column; gap: 8px"><span style="font-size: 16px; font-weight: 700">${t}</span><span style="font-size: 14px; line-height: 1.5; color: var(--ink3)">${d}</span></div>`).join('')}
      </div>
    </section>

    <section style="display: flex; flex-direction: column; gap: 28px">
      ${h2('Building it on Android', '06')}
      <ul style="margin: 0; padding-left: 22px; display: flex; flex-direction: column; gap: 12px; font-size: 16px; line-height: 1.55; color: var(--ink2); max-width: 110ch">
        ${ANDROID.map(t => `<li>${t}</li>`).join('\n        ')}
      </ul>
    </section>
  </div>
</div>`;

const LOGIC = `class Component extends DCLogic {
  renderVals() {
    const theme = this.props.theme ?? 'dark';
    return { rootClass: 'os' + (theme === 'light' ? ' light' : '') };
  }
}`;
const src = file('OpenScanner · Quiet glass design system', BODY, LOGIC, `{"theme":{"editor":"enum","options":["dark","light"],"default":"dark"},"$preview":{"width":1440,"height":${H}}}`)
  .replace('</style>', 'code{font-family:ui-monospace,Consolas,monospace;font-size:.92em;color:var(--ink)}\n</style>');
fs.writeFileSync(path.join(OUT, 'DesignSystem.dc.html'), src);
console.log('design system written, height', H);
