// SPDX-License-Identifier: AGPL-3.0-or-later
// node watchfaces/tools/frost500.cjs ../huawei-watchface-editor ../band [--check]
// Build a standalone 500 kcal edition. No step goal, phone polling or calorie-ratio input.
const fs = require('node:fs')
const path = require('node:path')
const assert = require('node:assert/strict')
const {createCanvas, ImageData} = require('@napi-rs/canvas')
const HW = require(path.resolve(process.argv[2], 'editor/core.js'))
const {budget} = require(path.resolve(process.argv[3], 'tools/endfield.cjs'))
const {RGB565, ARGB8888} = HW
const folder = path.resolve(__dirname, '..')
const prefix = path.join(folder, 'Band-Frost500')
const W = 194, H = 368, goal = 500
const transparent = [0, 0, 0, 0]
const offset = (x, y) => 4 * (y * W + x)
const pixel = (data, x, y) => data.subarray(offset(x, y), offset(x, y) + 4)
const layersOf = face => HW.readElements(face.layout, face.images, face.screen).filter(e => e.kind !== 'widget')

// Bottom to top, five dots per row and a one-pixel separator every 50 kcal.
function light(x, y) {
  const row = 196 - y, column = x - 148
  if (column < 0 || column >= 5 || row < 0 || row >= 109 || row % 11 === 10) return 0
  return (row - Math.floor(row / 11)) * 5 + column + 1
}
const tower = {x:147, y:76, width:6, height:122}
const windows = [
  {x:23, y:264, width:23, height:37, at:x => x < 34 ? 100 : 200},
  {x:106, y:217, width:12, height:37, at:() => 300},
  {x:78, y:151, width:10, height:30, at:() => 400}
]
const contains = (box, x, y) => x >= box.x && x < box.x + box.width && y >= box.y && y < box.y + box.height

function artwork(original) {
  const canvas = createCanvas(W, H), g = canvas.getContext('2d')
  g.putImageData(new ImageData(HW.toRGBA(original.images[1]), W, H), 0, 0)
  // Remove the old, now unused ratio track. Keep all live numbers separate from the art.
  g.fillStyle = '#0b0e13'
  g.fillRect(0, 301, W, 6)
  g.fillRect(10, 307, 82, 17)
  g.fillStyle = '#ffdb19'
  g.font = 'bold 12px Arial, sans-serif'
  g.textAlign = 'center'
  g.fillText('KCAL / 500', 51, 320)
  g.fillStyle = '#0e1921'
  g.fillRect(147, 87, 7, 111)
  g.fillStyle = '#394552'
  for (let y = 88; y <= 196; y++) for (let x = 148; x <= 152; x++) {
    if (light(x, y)) g.fillRect(x, y, 1, 1)
  }
  const off = g.getImageData(0, 0, W, H).data
  const on = off.slice()
  // Reuse the original illuminated windows. Feather their edges into the idle painting.
  for (const layer of layersOf(original).filter(e => e.source === 158)) {
    const rgba = HW.toRGBA(original.images[layer.image])
    for (let dy = 0; dy < layer.h; dy++) for (let dx = 0; dx < layer.w; dx++) {
      const x = layer.x + dx, y = layer.y + dy, i = 4 * (dy * layer.w + dx)
      if (!rgba[i + 3]) continue
      const box = windows.find(b => contains(b, x, y))
      if (!box) continue
      const edge = Math.min(x - box.x + 1, box.x + box.width - x, y - box.y + 1, box.y + box.height - y)
      const alpha = Math.min(1, edge / 3) * rgba[i + 3] / 255
      const point = pixel(on, x, y)
      for (let j = 0; j < 3; j++) point[j] += (rgba[i + j] - point[j]) * alpha
    }
  }
  for (let y = 88; y <= 196; y++) for (let x = 148; x <= 152; x++) {
    if (light(x, y)) on.set([255, 171 + 13 * (x - 148), 24, 255], offset(x, y))
  }
  for (let y = 77; y <= 85; y++) for (let x = 147; x <= 152; x++) {
    const radius = Math.hypot(x - 149.5, (y - 81) * .7)
    if (radius <= 2.8) on.set(radius < 1.2 ? [255, 255, 174, 255] : [255, 147, 0, 255], offset(x, y))
  }
  return {off, on}
}

// HWHD07 centres the run of decimal pictures about a fixed anchor. Each picture
// is two window widths wide. These are the halves visible through one window:
// anchor shift       1 digit        2 digits       3 digits       4 digits
// +3 widths          blank          blank          hundreds L     thousands R
// +1 width           units L        tens R         tens L         hundreds R
// -1 width           blank          units R        units L        tens R
// A transparent pixel keeps the preceding layer's decision. The last pass can
// therefore override the units only when the more significant digits differ.
function meterPasses() {
  return [
    // Seed the "tens greater" case only for numbers of at least three digits.
    [3, () => true],
    [1, (d, right, h, t) => right ? h === 0 && d > t : d <= t ? false : null],
    [-1, (d, right, h, t, u) => d >= u && (!right || h === 0) ? true : null],
    [1, (d, right, h, t, u) => {
      if (right) return h > 0 || d < t ? false : null
      if (h === 0 && t === 0) return d >= u
      return d < t ? false : null
    }],
    [3, (d, right, h) => right ? true : d === h ? null : d > h]
  ]
}

async function build() {
  const original = await HW.openHwt(fs.readFileSync(path.join(folder, 'Band-Frostworks.hwt')))
  const {off, on} = artwork(original)
  const face = await HW.newFace('Frost500', 'HWHD07')
  face.images[1] = HW.fromRGBA(RGB565, W, H, off, false)
  function add(image) {
    const same = face.images.findIndex(p => p.w === image.w && p.h === image.h && p.fmt === image.fmt &&
      Buffer.from(p.raw).equals(image.raw))
    return same < 0 ? face.images.push(image) - 1 : same
  }
  function picture(w, h, fmt, sample) {
    const rgba = new Uint8ClampedArray(w * h * 4)
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) rgba.set(sample(x, y), 4 * (y * w + x))
    return add(HW.fromRGBA(fmt, w, h, rgba, false))
  }
  const blank = add(HW.blankImage())
  const copy = i => add(original.images[i])
  function widget(layers) {
    const x = Math.min(...layers.map(l => l.x)), y = Math.min(...layers.map(l => l.y))
    const w = Math.max(...layers.map(l => l.x + l.w)) - x
    const h = Math.max(...layers.map(l => l.y + l.h)) - y
    assert(layers.length <= 5 && x >= 0 && y >= 0 && x + w <= W && y + h <= H)
    face.layout = HW.addWidget(face.layout, {rect:{x, y, w, h}, layers}).layout
  }
  function program({x, y, width:s, height:h}, shift, decide, fmt = ARGB8888) {
    const digits = Array.from({length:10}, (_, d) => picture(2 * s, h, fmt, (u, v) => {
      const px = x + u % s, py = y + v
      const state = decide(d, u >= s, px, py)
      return state === null ? transparent : pixel(state ? on : off, px, py)
    }))
    return {kind:'number', source:1, x:x + (shift - 4) * s, y, w:8 * s, h,
      align:1, digits, defaults:[blank, blank]}
  }
  const live = layersOf(original).filter(e => e.source !== undefined && e.source !== 158).map(e => {
    if (e.kind === 'number') return {...e, digits:e.digits.map(copy), defaults:[blank, blank]}
    if (e.kind === 'digit') return {...e, digits:e.digits.map(copy)}
    if (e.kind === 'bar') return {...e, image:copy(e.image)}
    return e
  })
  for (const clock of live.slice(0, 4)) face.layout = HW.addLayer(face.layout, 1, clock).layout
  const phases = windows.map(box => program(box, 3, (d, right, x) => right || d * 100 >= box.at(x), RGB565))
  widget(phases)
  const strip = meterPasses().map(([shift, decide], index) => program(tower, shift, (digit, right, x, y) => {
    const k = light(x, y) || goal
    return decide(digit, right, Math.floor(k / 100), Math.floor(k / 10) % 10, k % 10)
  }, index ? ARGB8888 : RGB565))
  widget(strip)
  // Restore the rest of the scene over the neighbouring decimal pictures.
  const zones = [...windows, tower]
  const w = Math.max(...[...phases, ...strip].map(l => l.x + l.w)), h = 301 - tower.y
  const mask = picture(w, h, ARGB8888, (x, dy) => {
    const y = dy + tower.y
    return zones.some(b => contains(b, x, y)) ? transparent : pixel(off, x, y)
  })
  widget([{kind:'image', image:mask, x:0, y:tower.y, w, h}, ...live.slice(4, 7)])
  widget(live.slice(7))
  return face
}

// Render the compiled resources at native resolution. No filtering between
// adjacent one-pixel lamps. Only the phone previews and picker use sample data.
function preview(face, kcal) {
  const pictures = face.images.map(im => {
    const c = createCanvas(im.w, im.h)
    c.getContext('2d').putImageData(new ImageData(HW.toRGBA(im), im.w, im.h), 0, 0)
    return c
  })
  const values = {1:kcal, 2:76, 4:18, 9:82, 54:9, 59:1, 60:3, 61:2, 62:8, 163:.82}
  const canvas = createCanvas(W, H), g = canvas.getContext('2d')
  g.imageSmoothingEnabled = false
  for (const e of layersOf(face)) {
    const {x, y, w, h} = e, value = values[e.source]
    if (e.kind === 'image') g.drawImage(pictures[e.image], x, y)
    else if (e.kind === 'digit') g.drawImage(pictures[e.digits[value]], x, y)
    else if (e.kind === 'number') {
      const run = String(value), width = pictures[e.image].width
      const left = x + e.anchor.x - Math.floor(run.length * width / 2)
      for (let i = 0; i < run.length; i++) g.drawImage(pictures[e.digits[run[i]]], left + i * width, y)
    } else if (e.kind === 'text') {
      g.font = 'bold 18px Arial, sans-serif'
      g.textAlign = 'center'
      g.fillStyle = 'rgb(' + e.color.slice(0, 3).join(',') + ')'
      g.fillText(String(value), x + w / 2, y + h / 2 + 6.4, w)
    } else if (e.kind === 'bar') {
      const width = Math.floor(w * value)
      g.drawImage(pictures[e.image], 0, 0, width, h, x, y, width, h)
    } else throw Error(e.kind)
  }
  return canvas
}

function resize(canvas, w, h) {
  const c = createCanvas(w, h), g = c.getContext('2d')
  g.imageSmoothingQuality = 'high'
  g.drawImage(canvas, 0, 0, w, h)
  return c
}

async function pack(face) {
  const cover = preview({...face, ...HW.parseBin(HW.buildBin(face))}, 381)
  const thumb = resize(cover, 126, 238).getContext('2d').getImageData(0, 0, 126, 238)
  face.images[0] = HW.fromRGBA(RGB565, 126, 238, thumb.data, false)
  const xml = Buffer.from(face.entries.find(f => f.name === 'description.xml').data).toString()
    .replace('<title-cn>Frost500', '<title-cn>雪雾工厂 500').replaceAll('>me<', '>Band<')
  const files = [
    {name:'description.xml', data:Buffer.from(xml)},
    {name:'com.huawei.watchface', data:HW.buildBin(face)},
    {name:'preview/cover.jpg', data:resize(cover, 506, 960).toBuffer('image/jpeg', 94)},
    {name:'preview/icon_small.jpg', data:resize(cover, 206, 390).toBuffer('image/jpeg', 94)}
  ]
  const hashes = await Promise.all(files.map(e => HW.sha256(e.data)))
  return HW.writeZip([...files, {name:'hashCode', data:Buffer.from(hashes.join(','))}])
}

// Read each pixel from the final HWT, separately from the canvas preview and
// the compiler's per-digit comparisons. Check all four-digit raw kcal values.
function verify(face) {
  const layers = layersOf(face)
  const {structure, cache} = budget(face)
  const flash = face.images.reduce((total, pic) => total + HW.packedSize(pic), 0)
  assert(layers.length <= 25 && flash <= 750 * 1024 && cache <= 790 * 1024 && structure <= 19 * 1024)
  assert(face.images.every(pic => pic.raw.length <= 338 * 1024))
  assert(layers.every(e => e.x >= 0 && e.y >= 0 && e.x + e.w <= W && e.y + e.h <= H))
  assert(!layers.some(e => e.source === 158))
  const active = layers.filter(e => e.y >= 301 || e.source !== 1)
  assert.deepEqual(active.map(e => e.source).filter(s => s != null), [59,60,61,62,1,2,4,163,54,9])
  const pictures = face.images.map(pic => HW.toRGBA(pic))
  const controls = layers.filter(e => e.kind === 'image' || e.source === 1 && e.y < 301).reverse()
  function at(run, x, y) {
    for (const e of controls) {
      const dy = y - e.y
      if (dy < 0 || dy >= e.h) continue
      let dx = x - e.x, id = e.image
      if (e.kind === 'number') {
        assert.equal(e.align, 1)
        const width = face.images[id].w
        dx -= e.w / 2 - Math.floor(run.length * width / 2)
        if (dx < 0 || dx >= run.length * width) continue
        id = e.digits[run[Math.floor(dx / width)]]
        dx %= width
      }
      const width = face.images[id].w
      if (dx < 0 || dx >= width) continue
      const i = (dy * width + dx) * 4, data = pictures[id]
      if (data[i + 3]) return data[i] * 65536 + data[i + 1] * 256 + data[i + 2]
    }
    throw Error('Unpainted coordinate ' + [x, y])
  }
  const samples = []
  for (const box of windows) {
    for (const threshold of new Set(Array.from({length:box.width}, (_, i) => box.at(box.x + i)))) {
      let sample, max = 0
      for (let x = box.x; x < box.x + box.width; x++) for (let y = box.y; y < box.y + box.height; y++) {
        if (box.at(x) !== threshold) continue
        const off = at('0', x, y), on = at('500', x, y)
        if (on - off > max) { max = on - off; sample = {x, y, threshold, off, on} }
      }
      assert(sample, 'Missing light at ' + threshold)
      samples.push(sample)
    }
  }
  assert.deepEqual(samples.map(p => p.threshold), [100, 200, 300, 400])
  for (let kcal = 0; kcal <= 9999; kcal++) {
    const run = String(kcal)
    for (let i = 0; i < 500; i++) {
      const x = 148 + i % 5, y = 196 - Math.floor(i / 5) - Math.floor(i / 50)
      const lit = (at(run, x, y) >> 16) > 200
      if (lit !== (kcal > i)) throw Error('Incorrect lamp ' + (i + 1) + ' at ' + kcal)
    }
    assert.equal((at(run, 148, 81) & 255) < 32, kcal >= 500, 'Beacon at ' + kcal)
    for (const p of samples) assert.equal(at(run, p.x, p.y), kcal >= p.threshold ? p.on : p.off)
  }
  console.log('Verified 0–9999 kcal, all 500 lamps, four milestones and the beacon',
    {structure, cache, flash, layers:layers.length, images:face.images.length})
}

async function main() {
  const checking = process.argv.includes('--check')
  const hwt = checking ? fs.readFileSync(prefix + '.hwt') : await pack(await build())
  const face = await HW.openHwt(hwt)
  const binary = HW.buildBin(face)
  assert.deepEqual(Buffer.from(binary), Buffer.from(face.entries.find(e => e.name === 'com.huawei.watchface').data))
  assert(binary.length <= 800 * 1024 && hwt.length <= 800 * 1024)
  verify(face)
  if (checking) return
  fs.writeFileSync(prefix + '.hwt', hwt)
  for (const [i, n] of [0, 381, 499, 500].entries()) {
    const canvas = preview(face, n)
    fs.writeFileSync(prefix + '-' + i + '.webp', canvas.toBuffer('image/webp', 100))
  }
  console.log({hwt:hwt.length, binary:binary.length})
}

main().catch(e => { console.error(e); process.exitCode = 1 })
