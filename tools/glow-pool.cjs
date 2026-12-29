// SPDX-License-Identifier: AGPL-3.0-or-later
// node tools/glow-pool.cjs ../huawei-watchface-editor ../band
// Reuse the original four scenes, time glyphs, health widgets and Band's renderer.
const fs = require('node:fs')
const path = require('node:path')
const assert = require('node:assert/strict')
const HW = require(path.resolve(process.argv[2], 'editor/core.js'))
const band = path.resolve(process.argv[3])
const {decode, budget} = require(path.join(band, 'tools/endfield.cjs'))
const out = path.resolve(__dirname, '../watchfaces/Band-GlowPool')

async function main() {
  const original = await HW.openHwt(fs.readFileSync(path.join(band, 'app/src/main/assets/Band-GlowPool.hwt')))
  const groups = HW.fields(original.layout)
  const [background, date, widgets] = groups.filter(g => g.f === 1)
  const periods = HW.readElements(date.raw, original.images).find(l => l.source === 99)
  const [blue, amber, red, night] = [4, 9, 10, 0].map(i => periods.digits[i])
  const clear = original.images.length
  const images = [...original.images, HW.blankImage()]
  // HWHD07 selected pictures support hour units (60), minute tens (61) and
  // two-hour periods (99), but not the raw hour. Draw bottom to top.
  let layout = background.raw
  function select(group, source, digits) {
    layout = HW.addLayer(layout, group, {kind:'digit', x:0, y:0, source, digits}).layout
  }
  select(1, 61, [amber,amber,amber,red,red,red])
  // Only visible at 11, 12, 17 and 18. Cover both 12-hour and 24-hour digits.
  select(1, 60, [amber,blue,amber,amber,amber,amber,clear,amber,clear,amber])
  // The periods start at 23, 01, 03, ... . Leave 11–12 and 17–18 transparent.
  select(2, 99, [night,night,night,night,blue,blue,clear,amber,amber,clear,red,night])
  layout = new Uint8Array(Buffer.concat([layout, widgets.raw, ...groups.filter(g => g.f !== 1).map(g => g.raw)]))
  const binary = HW.buildBin({...original, images, layout})
  const files = original.entries.filter(e => e.name !== 'hashCode').map(({name, data}) => {
    if (name === 'com.huawei.watchface') data = binary
    if (name === 'description.xml')
      data = Buffer.from(Buffer.from(data).toString().replace('<version>2.1.1<', '<version>2.1.2<'))
    return {name, data}
  })
  const hashes = await Promise.all(files.map(f => HW.sha256(f.data)))
  const hwt = await HW.writeZip([...files, {name:'hashCode', data:Buffer.from(hashes.join(','))}])
  const face = await HW.openHwt(hwt)
  assert.deepEqual(HW.buildBin(face), binary)
  const {layers, render} = decode(face)
  const {structure, cache} = budget(face)
  assert(layers.length <= 25 && structure <= 19 * 1024 && cache <= 790 * 1024)
  assert(binary.length <= 800 * 1024 && hwt.length <= 1300000)
  const selectors = layers.slice(1, 4)
  assert.deepEqual(selectors.map(l => l.source), [61, 60, 99])
  for (let t = 0; t < 1440; t++) {
    const h = Math.floor(t / 60)
    const expected = t < 420 || t >= 1260 ? night : t < 720 ? blue : t < 1110 ? amber : red
    for (const hour of [h, h % 12 || 12]) {
      const values = [Math.floor(t % 60 / 10), hour % 10, Math.floor((h + 1) % 24 / 2)]
      const visible = selectors.map((l, i) => l.digits[values[i]]).filter(i => i !== clear)
      assert.equal(visible.at(-1), expected, 'minute ' + t)
    }
  }
  fs.writeFileSync(out + '.hwt', hwt)
  for (const [i, t] of [420, 720, 1110, 1260].entries()) {
    const preview = render({hour:Math.floor(t / 60), minute:t % 60})
    fs.writeFileSync(out + '-' + i + '.webp', preview.toBuffer('image/webp', 100))
  }
  console.log({hwt:hwt.length, payload:binary.length, structure, cache, layers:layers.length})
}

main().catch(e => { console.error(e); process.exitCode = 1 })
