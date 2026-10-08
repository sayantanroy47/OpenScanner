#!/usr/bin/env node
// SPDX-License-Identifier: AGPL-3.0-or-later
/**
 * The design-fidelity report (M1 task 1.2-08).
 *
 * Renders every approved artboard to PNG and builds one HTML page that puts each Roborazzi screenshot next to
 * the artboard it is supposed to match, so a reviewer can compare them **by eye**. That is the point of the
 * task and not a shortcut: font rasterisation differs between Chrome and Android, so a pixel diff would be
 * dominated by the text and would say nothing about the layout, the colour or the glass.
 *
 * ## Why this is a script and not a Gradle task
 *
 * It needs three things Gradle does not have: a **Node** runtime to expand the `.dc.html` templates (the
 * prototype's own `generator/check.js`), a **browser** to rasterise them, and a filesystem to assemble a page.
 * Gradle's job is therefore only to find those tools and call this — and to fail with a message that names what
 * is missing, because "designFidelity did nothing" is the worst possible outcome for a gate.
 *
 * ## Why Chrome directly, and not Puppeteer or Playwright
 *
 * Chrome's `--headless --screenshot` is enough for a static page, and both alternatives would mean a Node
 * dependency tree downloaded at build time — which this project's supply-chain rules (1.1-09, `checkFossClasspath`
 * and the dependency-verification metadata) exist to prevent. **A browser is found on the machine or the report
 * says it could not be built**; nothing is fetched.
 *
 * Usage:
 *   node render-artboards.mjs --out <dir> [--screenshots <dir>] [--prototype <dir>] [--chrome <path>] [--node <path>]
 */

import { execFileSync } from 'node:child_process'
import { existsSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const HERE = dirname(fileURLToPath(import.meta.url))

/** The artboards, and the screen each one is the reference for. */
const ARTBOARDS = [
  { name: 'Main', light: 'MainLight', screen: 'Library', module: 'library' },
  { name: 'Document', light: 'DocumentLight', screen: 'Document', module: 'document' },
  { name: 'Review', light: 'ReviewLight', screen: 'Review', module: 'editor' },
  { name: 'Share', light: 'ShareLight', screen: 'Share', module: 'sendto' },
  { name: 'Search', light: 'SearchLight', screen: 'Search', module: 'search' },
  { name: 'Settings', light: 'SettingsLight', screen: 'Settings', module: 'settings' },
  { name: 'Camera', light: null, screen: 'Camera', module: 'camera' },
]

/**
 * The size the artboards are captured at.
 *
 * 430×932 is a Pixel-class phone in CSS pixels, which is the frame the boards are drawn in — so the render is
 * the artboard's own size rather than a resize of it, and the comparison against a 320×470 Roborazzi baseline
 * is a comparison of *layout* at two scales instead of a comparison of one image with itself.
 */
const VIEWPORT = { width: 430, height: 932 }

function parseArgs(argv) {
  const args = { out: null, screenshots: null, prototype: null, chrome: null, node: process.execPath }
  for (let i = 0; i < argv.length; i += 1) {
    const key = argv[i]
    if (!key.startsWith('--')) continue
    const value = argv[i + 1]
    args[key.slice(2)] = value
    i += 1
  }
  if (!args.out) throw new Error('--out <dir> is required')
  args.out = resolve(args.out)
  args.prototype = resolve(args.prototype ?? join(HERE, '..', '..', '..', 'docs', 'design', 'prototype'))
  args.screenshots = args.screenshots ? resolve(args.screenshots) : null
  return args
}

/** The Chrome/Edge executables to try, in order. `--chrome` wins. */
function findBrowser(explicit) {
  const candidates = [
    explicit,
    process.env.CHROME_PATH,
    'C:/Program Files/Google/Chrome/Application/chrome.exe',
    'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
    'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
    '/usr/bin/google-chrome',
    '/usr/bin/chromium',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  ].filter(Boolean)
  for (const candidate of candidates) {
    if (existsSync(candidate)) return candidate
  }
  return null
}

/**
 * Renders the `.dc.html` templates to standalone HTML with the prototype's own expander.
 *
 * `generator/check.js` is written as a script rather than a module, so it is invoked as one via `node`. Using
 * it rather than re-implementing `sc-if`/`sc-for` is the whole reason the artboards can be trusted here: the
 * renderer is the prototype's own, so a template that renders for its author renders for this report.
 */
function renderTemplates({ node, prototype, out, names }) {
  const check = join(prototype, 'generator', 'check.js')
  if (!existsSync(check)) throw new Error(`the prototype's renderer is missing: ${check}`)
  const htmlDir = join(out, 'html')
  mkdirSync(htmlDir, { recursive: true })
  execFileSync(node, [check, prototype, htmlDir, ...names], { stdio: 'inherit' })
  return htmlDir
}

/** Screenshots the rendered HTML, one PNG per name. */
function screenshot({ chrome, htmlDir, pngDir, names }) {
  mkdirSync(pngDir, { recursive: true })
  for (const name of names) {
    const source = join(htmlDir, `${name}.html`)
    const target = join(pngDir, `${name}.png`)
    execFileSync(
      chrome,
      [
        '--headless',
        '--disable-gpu',
        '--hide-scrollbars',
        // A file:// page has no network to wait for, but the boards carry CSS animations with delays and a
        // `virtual-time-budget` is what lets them finish. Without it the capture can land mid-entrance and the
        // report would show a screen that never exists.
        '--virtual-time-budget=4000',
        `--window-size=${VIEWPORT.width},${VIEWPORT.height}`,
        `--screenshot=${target}`,
        `file:///${source.replace(/\\/g, '/')}`,
      ],
      // Chrome logs extension-registry noise to stderr on Windows that is not a failure; swallowing it here
      // keeps the Gradle output readable without hiding a real exit code.
      { stdio: ['ignore', 'ignore', 'ignore'] },
    )
    if (!existsSync(target)) throw new Error(`Chrome produced no screenshot for ${name}`)
  }
}

/**
 * Every Roborazzi baseline under `root`, grouped by the module directory it lives in.
 *
 * **Only `src/test/screenshots` is walked**, which is where the lane's baselines live. A plain recursive walk
 * from the repository root finds `build/` copies of the same PNGs (Roborazzi writes results under
 * `build/outputs/roborazzi`), and indexing those inflates the count with duplicates of the images already
 * listed — a report that shows every screen twice is a report nobody trusts.
 */
function findScreenshots(root) {
  const found = []
  if (!root || !existsSync(root)) return found
  const walk = (dir) => {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const full = join(dir, entry.name)
      if (!entry.isDirectory()) continue
      // Skip build output entirely; a baseline never lives there.
      if (entry.name === 'build' || entry.name === 'node_modules' || entry.name === '.git') continue
      if (entry.name === 'screenshots' && full.replace(/\\/g, '/').includes('/src/test/')) {
        for (const png of readdirSync(full, { withFileTypes: true })) {
          if (png.isFile() && png.name.endsWith('.png')) found.push(join(full, png.name))
        }
        continue
      }
      walk(full)
    }
  }
  walk(root)
  return found
}

/**
 * Groups a baseline's filename into theme, glass tier and state.
 *
 * The lane's names are `<theme>_<tier>[_rtl][_font200]_<screen>_<state>.png`, and parsing them is what lets
 * the report put a *dark frosted* screenshot under the dark artboard rather than in one undifferentiated pile.
 * A name that does not parse is still listed, under "unmatched", rather than dropped — a screenshot missing
 * from the report is a screen nobody reviews.
 */
function parseName(file) {
  const base = file.replace(/\.png$/, '')
  const theme = base.startsWith('dark') ? 'dark' : base.startsWith('light') ? 'light' : 'unknown'
  const tier = ['full', 'reduced', 'frosted'].find((t) => base.includes(`_${t}_`)) ?? 'unknown'
  const rtl = base.includes('_rtl') || base.includes('_rtl_')
  return { base, theme, tier, rtl }
}

function escapeHtml(value) {
  return String(value).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]))
}

function buildReport({ out, artboards, screenshots, browser, missing }) {
  const rows = artboards
    .map((board) => {
      const shots = screenshots.filter((shot) => board.modules.includes(shot.module))
      const cards = shots.length
        ? shots
            .map(
              (shot) => `
          <figure class="shot">
            <img src="${escapeHtml(shot.relative)}" alt="${escapeHtml(shot.base)}" loading="lazy">
            <figcaption>${escapeHtml(shot.base)}<br><span class="meta">${shot.theme} · ${shot.tier}${
              shot.rtl ? ' · RTL' : ''
            }</span></figcaption>
          </figure>`,
            )
            .join('')
        : '<p class="none">No screenshots for this screen yet. The fidelity table in the plan names what it is compared with; a screen with no baseline is a screen nobody reviews.</p>'
      return `
      <section>
        <h2>${escapeHtml(board.screen)}</h2>
        <p class="meta">Artboard: <code>${escapeHtml(board.name)}.dc.html</code>${
          board.light ? ` and <code>${escapeHtml(board.light)}.dc.html</code>` : ''
        }</p>
        <div class="pair">
          <div class="artboards">
            ${board.rendered
              .map(
                (png) => `
              <figure class="shot">
                <img src="${escapeHtml(png.relative)}" alt="${escapeHtml(png.name)}" loading="lazy">
                <figcaption><strong>artboard</strong> ${escapeHtml(png.name)}<br><span class="meta">${
                  png.theme
                }</span></figcaption>
              </figure>`,
              )
              .join('')}
          </div>
          <div class="shots">${cards}</div>
        </div>
      </section>`
    })
    .join('\n')

  const unmatched = screenshots.filter((shot) => !artboards.some((b) => b.modules.includes(shot.module)))
  const unmatchedBlock = unmatched.length
    ? `<section><h2>Unmatched</h2><p class="meta">Baselines whose module maps to no artboard. Listed rather than dropped: a screenshot missing from this report is a screen nobody reviews.</p><div class="shots">${unmatched
        .map(
          (shot) => `<figure class="shot"><img src="${escapeHtml(shot.relative)}" loading="lazy"><figcaption>${escapeHtml(
            shot.base,
          )}</figcaption></figure>`,
        )
        .join('')}</div></section>`
    : ''

  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>Design fidelity report</title>
<style>
  :root { color-scheme: dark; }
  body { margin: 0; padding: 32px; background: #161412; color: #F5F0E8;
         font: 14px/1.5 ui-sans-serif, system-ui, -apple-system, "Segoe UI", sans-serif; }
  h1 { font-size: 28px; margin: 0 0 4px; letter-spacing: -.02em; }
  h2 { font-size: 20px; margin: 40px 0 4px; padding-top: 20px; border-top: 1px solid rgba(255,255,255,.09); }
  code { background: rgba(255,255,255,.06); padding: 1px 5px; border-radius: 4px; }
  .meta { color: rgba(245,240,232,.58); font-size: 12px; }
  .none { color: rgba(245,240,232,.58); font-style: italic; }
  .pair { display: grid; grid-template-columns: minmax(430px, 430px) 1fr; gap: 24px; align-items: start; }
  .artboards { display: flex; gap: 16px; flex-wrap: wrap; }
  .shots { display: flex; gap: 16px; flex-wrap: wrap; }
  figure { margin: 0; }
  .shot img { display: block; border: 1px solid rgba(255,255,255,.11); border-radius: 12px; background: #000; }
  .artboards .shot img { width: 430px; }
  .shots .shot img { width: 214px; }
  figcaption { margin-top: 6px; font-size: 11px; color: rgba(245,240,232,.8); max-width: 430px; }
  .warn { background: rgba(242,177,58,.12); border: 1px solid rgba(242,177,58,.4); border-radius: 12px;
          padding: 12px 16px; margin: 16px 0; }
</style>
</head>
<body>
<h1>Design fidelity report</h1>
<p class="meta">Every approved artboard next to the Roborazzi baseline for the same screen. **Reviewed by eye, not
pixel-diffed**: font rasterisation differs between Chrome and Android, so a diff would be dominated by type and
would say nothing about layout, colour or glass.</p>
${missing.length ? `<div class="warn"><strong>Some artboards did not render.</strong><br>${missing.map(escapeHtml).join('<br>')}</div>` : ''}
<p class="meta">Browser: <code>${escapeHtml(browser)}</code> · viewport ${VIEWPORT.width}×${VIEWPORT.height}</p>
${rows}
${unmatchedBlock}
</body>
</html>
`
}

function main() {
  const args = parseArgs(process.argv.slice(2))
  const browser = findBrowser(args.chrome)
  if (!browser) {
    // The message names every path tried, because "no browser" with no list is a dead end for whoever has to
    // make this work — and a gate that silently does nothing is worse than one that fails loudly.
    throw new Error(
      'No Chrome or Edge found for the fidelity report. Set CHROME_PATH or pass --chrome <path>. Tried:\n' +
        '  CHROME_PATH, C:/Program Files/Google/Chrome/Application/chrome.exe, ' +
        'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe, /usr/bin/google-chrome',
    )
  }
  mkdirSync(args.out, { recursive: true })

  const dark = ARTBOARDS.map((b) => b.name)
  const light = ARTBOARDS.filter((b) => b.light).map((b) => b.light)
  const allNames = [...dark, ...light]

  const htmlDir = renderTemplates({ node: args.node, prototype: args.prototype, out: args.out, names: allNames })
  const pngDir = join(args.out, 'artboards')
  screenshot({ chrome: browser, htmlDir, pngDir, names: allNames })

  const missing = []
  const renderedFor = (board) => {
    const list = []
    const push = (name, theme) => {
      const file = join(pngDir, `${name}.png`)
      if (existsSync(file)) {
        list.push({ name: `${name}.dc.html`, theme, relative: `artboards/${name}.png` })
      } else {
        missing.push(`${name}.dc.html`)
      }
    }
    push(board.name, board.name.endsWith('Light') ? 'light' : 'dark')
    if (board.light) push(board.light, 'light')
    return list
  }

  const shots = findScreenshots(args.screenshots).map((file) => {
    const { base, theme, tier, rtl } = parseName(file)
    // `relative` is computed from the output directory, so the report is portable: a `--screenshots` root
    // anywhere on disk produces a page whose `<img src>` still resolves.
    const absolute = resolve(file)
    const relative = absolute.startsWith(args.out) ? absolute.slice(args.out.length + 1) : absolute
    return {
      base,
      theme,
      tier,
      rtl,
      module: moduleOf(absolute),
      relative: relative.replace(/\\/g, '/'),
    }
  })

  const boards = ARTBOARDS.map((board) => ({
    ...board,
    modules: [board.module],
    rendered: renderedFor(board),
  }))

  const report = buildReport({ out: args.out, artboards: boards, screenshots: shots, browser, missing })
  writeFileSync(join(args.out, 'index.html'), report)
  process.stdout.write(
    `[designFidelity] ${boards.length} artboards rendered, ${shots.length} screenshots indexed` +
      (missing.length ? `, ${missing.length} artboard(s) MISSING` : '') +
      `\n[designFidelity] ${join(args.out, 'index.html')}\n`,
  )
  if (missing.length) process.exitCode = 1
}

/** `.../feature/library/impl/src/test/screenshots/x.png` -> `library`. */
function moduleOf(absolutePath) {
  const parts = absolutePath.split(/[\\/]/)
  const featureIndex = parts.lastIndexOf('feature')
  if (featureIndex >= 0 && parts[featureIndex + 1] === 'camera') return 'camera'
  if (featureIndex >= 0 && parts.length > featureIndex + 1) return parts[featureIndex + 1]
  if (parts.includes('app')) return 'app'
  return 'unknown'
}

main()
