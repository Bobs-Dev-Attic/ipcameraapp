/* What the live view and the recordings share, then the live view. $, make, tick, get, send and attempt are in index.html. */
const SVG = 'http://www.w3.org/2000/svg'
function shape(kind, values, text) {
  const element = document.createElementNS(SVG, kind)
  for (const [key, value] of Object.entries(values)) element.setAttribute(key, value)
  if (text) element.textContent = text
  return element
}
const between = (value, least, most) => Math.min(most, Math.max(least, value))
function button(text, action, name = 'plain', label = '') {
  const one = make('button', text, name)
  one.type = 'button'; one.onclick = action
  if (label) { one.title = label; one.setAttribute('aria-label', label) }
  return one
}

/* Lets a picture be zoomed with the wheel, two fingers, a double click, buttons or the keyboard, and be moved.
   While draw returns true, one finger or the mouse draws instead. */
function zoomable(stage, content, { draw = () => false, changed = () => {} } = {}) {
  let scale = 1, x = 0, y = 0, drawing = false, moved = false
  const fingers = new Map()
  const apply = () => {
    x = between(x, stage.clientWidth * (1 - scale), 0); y = between(y, stage.clientHeight * (1 - scale), 0)
    content.style.transform = `translate(${x}px, ${y}px) scale(${scale})`
    stage.classList.toggle('zoomed', scale > 1)
    changed(scale)
  }
  /* px and py are where in the stage the picture should stay in place. */
  const zoom = (factor, px = stage.clientWidth / 2, py = stage.clientHeight / 2) => {
    const next = between(scale * factor, 1, 12)
    x = px - (px - x) * next / scale; y = py - (py - y) * next / scale; scale = next
    apply()
  }
  const place = event => { const box = stage.getBoundingClientRect(); return [event.clientX - box.left - stage.clientLeft, event.clientY - box.top - stage.clientTop] }
  /* As fractions of the picture. */
  const inPicture = event => { const box = content.getBoundingClientRect(); return [between((event.clientX - box.left) / box.width, 0, 1), between((event.clientY - box.top) / box.height, 0, 1)] }
  stage.addEventListener('wheel', event => { event.preventDefault(); zoom(Math.exp(-event.deltaY * (event.deltaMode ? 0.05 : 0.0015)), ...place(event)) }, { passive: false })
  stage.addEventListener('pointerdown', event => {
    if (event.button || event.target.closest('button')) return
    stage.setPointerCapture(event.pointerId); fingers.set(event.pointerId, place(event)); moved = false
    if (fingers.size === 1) drawing = draw('start', ...inPicture(event))
    else if (drawing) { draw('cancel'); drawing = false }
  })
  stage.addEventListener('pointermove', event => {
    const before = fingers.get(event.pointerId)
    if (!before) return
    if (drawing) return draw('move', ...inPicture(event))
    const now = place(event)
    if (Math.hypot(now[0] - before[0], now[1] - before[1]) > 1) moved = true
    const other = [...fingers].find(([id]) => id !== event.pointerId)
    fingers.set(event.pointerId, now)
    if (other) {
      const o = other[1], far = Math.hypot(before[0] - o[0], before[1] - o[1])
      if (far > 10) zoom(Math.hypot(now[0] - o[0], now[1] - o[1]) / far, (now[0] + o[0]) / 2, (now[1] + o[1]) / 2)
    } else { x += now[0] - before[0]; y += now[1] - before[1]; apply() }
  })
  const up = event => {
    if (!fingers.delete(event.pointerId)) return
    if (drawing) { drawing = false; draw(event.type === 'pointerup' ? 'end' : 'cancel', ...inPicture(event)) }
  }
  stage.addEventListener('pointerup', up); stage.addEventListener('pointercancel', up)
  stage.addEventListener('dblclick', event => { if (!draw('can')) scale > 1 ? reset() : zoom(2.5, ...place(event)) })
  stage.addEventListener('keydown', event => {
    const step = { ArrowLeft: [60, 0], ArrowRight: [-60, 0], ArrowUp: [0, 60], ArrowDown: [0, -60] }[event.key]
    if (event.key === '+' || event.key === '=') zoom(1.4)
    else if (event.key === '-') zoom(1 / 1.4)
    else if (event.key === '0') reset()
    else if (step && scale > 1) { x += step[0]; y += step[1]; apply() } else return
    event.preventDefault(); event.stopPropagation()
  })
  const reset = () => { scale = 1; x = y = 0; apply() }
  new ResizeObserver(apply).observe(stage)
  return { zoom, reset, wasMoved: () => moved }
}
function zoomButtons(view, stage) {
  const amount = make('span', '1.0×', 'soft'), full = button('Full screen', () => document.fullscreenElement ? document.exitFullscreen() : stage.requestFullscreen())
  const all = [button('−', () => view.zoom(1 / 1.4), 'plain', 'Zoom out'), amount, button('+', () => view.zoom(1.4), 'plain', 'Zoom in'), button('Whole picture', view.reset), full]
  return { all, show: scale => { amount.textContent = scale.toFixed(1) + '×' } }
}

/* Draws a box with a name. The size of the letters and lines stays the same when the picture is zoomed. */
function drawBox(layer, [left, top, right, bottom], text, color, scale) {
  const { width, height } = layer.viewBox.baseVal, unit = height / Math.max(200, layer.closest('.stage').clientHeight) / scale
  const x = left * width, y = top * height, letters = 14 * unit
  layer.append(shape('rect', { x, y, width: (right - left) * width, height: (bottom - top) * height, fill: 'none', stroke: color, 'stroke-width': 2 * unit }))
  const ty = y > letters * 1.4 ? y - letters * 0.35 : y + letters * 1.05
  layer.append(shape('text', { x: x + 2 * unit, y: ty, fill: color, 'font-size': letters, 'paint-order': 'stroke', stroke: '#000', 'stroke-width': 3 * unit }, text))
}
function fitLayer(layer, stage, width, height) {
  const box = `0 0 ${Math.round(1000 * width / height)} 1000`
  if (layer.getAttribute('viewBox') === box) return
  layer.setAttribute('viewBox', box); stage.style.aspectRatio = `${width} / ${height}`; stage.style.setProperty('--shape', width / height)
}

/* Chooses among everything the models know. Its value is an empty list for everything, or what the app chose. */
function kindPicker(chosen) {
  const holder = make('div', '', 'kinds'), groups = make('div'), usual = ['People', 'Vehicles', 'Animals']
  const mode = choice('Objects to look for', 'kindMode', [['', 'everything, or what the app chose'], ['some', 'only these']], chosen.length ? 'some' : '')
  const boxes = () => [...groups.querySelectorAll('input[name]')]
  for (const [title, names] of choices.kinds) {
    const part = make('details'), head = make('summary'), inside = make('fieldset'), all = make('input'), count = make('span', '', 'soft')
    all.type = 'checkbox'; all.setAttribute('aria-label', 'All: ' + title)
    inside.append(...names.map(name => tick(name, name, chosen.includes(name))))
    const update = () => {
      const on = inside.querySelectorAll('input:checked').length
      all.checked = on === names.length; all.indeterminate = on > 0 && on < names.length
      count.textContent = on ? ` ${on} of ${names.length}` : ''
    }
    all.onclick = event => event.stopPropagation()
    all.onchange = event => { event.stopPropagation(); inside.querySelectorAll('input').forEach(box => { box.checked = all.checked }); update(); holder.dispatchEvent(new Event('change', { bubbles: true })) }
    inside.onchange = update
    head.append(all, ' ' + title, count); part.append(head, inside); part.update = update; update()
    groups.append(part)
  }
  const select = mode.querySelector('select')
  const show = () => { groups.hidden = !select.value }
  select.addEventListener('change', () => {
    if (select.value && !boxes().some(box => box.checked)) {
      const names = choices.kinds.filter(([title]) => usual.includes(title)).flatMap(([, names]) => names)
      boxes().forEach(box => { box.checked = names.includes(box.name) }); groups.querySelectorAll('details').forEach(part => part.update())
    }
    show()
  })
  show(); holder.append(mode, groups)
  holder.value = () => {
    const names = select.value ? boxes().filter(box => box.checked).map(box => box.name) : []
    if (select.value && !names.length) throw new Error('Tick at least one kind of object, or choose “everything”.')
    return names
  }
  return holder
}
const SURENESS = [[0, 'as set in the app, or usual'], ...[30, 40, 50, 60, 70, 80].map(n => [n, `at least ${n} %`])]
/* The settings that the live view and the Detection tab both offer. */
function lookFields(look) {
  const holder = make('div', '', 'inside'), kinds = kindPicker(look.kinds)
  holder.append(kinds, choice('How sure to be of an object', 'sureness', SURENESS, look.sureness),
    tick('Save a picture of each visitor’s face', 'faces', look.faces), tick('Alert for every face', 'alertFaces', look.alertFaces),
    tick('Read and save license plates', 'plates', look.plates), tick('Alert for every plate. Flagged plates always alert.', 'alertPlates', look.alertPlates),
    make('p', 'Faces and plates need the camera’s large stream, which is more work for the PC. The camera has to be near enough: a plate should fill about a twentieth of the picture’s width.', 'soft'))
  const field = name => holder.querySelector(`[name=${name}]`)
  /* An alert needs what it is about. */
  for (const [base, alert] of [['faces', 'alertFaces'], ['plates', 'alertPlates']]) {
    const sync = () => { field(alert).disabled = !field(base).checked; if (!field(base).checked) field(alert).checked = false }
    field(base).addEventListener('change', sync); sync()
  }
  holder.value = () => ({ kinds: kinds.value(), sureness: Number(field('sureness').value), faces: field('faces').checked, plates: field('plates').checked,
    alertFaces: field('alertFaces').checked, alertPlates: field('alertPlates').checked })
  return holder
}
const NO_LOOK = { follow: true, sureness: 0, kinds: [], sensitivity: '', faces: false, plates: false, alertFaces: false, alertPlates: false }

/* The live view. Zones and lines are kept the way the camera sends the picture, so they are turned if the picture is. */
const COLUMNS = 32, ROWS = 18
const WAYS = { BOTH: 'in both directions', FORWARD: 'along the arrow', BACK: 'along the arrow' }
let live = null
function openLive(camera, look) {
  closeLive()
  const l = live = { camera, scale: 1, ignored: new Set(), wires: [], mode: '', dirty: false, objects: [] }
  const flipX = camera.flipHorizontal, flipY = camera.flipVertical
  const turn = (x, y) => [flipX ? 1 - x : x, flipY ? 1 - y : y]
  if (camera.zone) [...camera.zone].forEach((sign, cell) => { if (sign === '0') l.ignored.add(cell) })
  l.wires = camera.wires.map(text => { const [a, b, c, d, way] = text.split(','); return { ends: [a, b, c, d].map(Number), way } })

  const stage = make('div', '', 'stage'), content = make('div', '', 'content'), picture = make('img'), layer = shape('svg', { viewBox: '0 0 1778 1000', preserveAspectRatio: 'none', 'aria-hidden': true })
  const zoneLayer = shape('g', {}), wireLayer = shape('g', {}), boxLayer = shape('svg', { viewBox: '0 0 1778 1000', preserveAspectRatio: 'none', 'aria-hidden': true })
  const message = make('p', 'Connecting…', 'message'), state = make('span', '', 'soft'), saved = make('span'), saving = make('div', '', 'saving')
  stage.tabIndex = 0; stage.setAttribute('aria-label', `Live picture of ${camera.name}. Plus and minus zoom, arrow keys move.`); picture.alt = ''; picture.draggable = false
  layer.append(zoneLayer, wireLayer); content.append(picture, layer, boxLayer); stage.append(content, message)

  let start = null, erase = false, brush = 1.3
  const draw = (step, x, y) => {
    if (step === 'can') return !!l.mode
    if (!l.mode) return false
    if (step === 'cancel') { start = null; l.draft = null; drawWires(); return true }
    const [cx, cy] = turn(x, y)
    if (l.mode === 'zone') { if (step !== 'end') paint(cx, cy); return true }
    if (step === 'start') { if (l.wires.length >= choices.mostWires) { note(`There can be ${choices.mostWires} lines. Remove one first.`); return true } start = [cx, cy] }
    if (!start) return true
    l.draft = { ends: [...start, cx, cy], way: 'BOTH' }
    if (step === 'end') {
      if (Math.hypot(cx - start[0], cy - start[1]) >= 0.05) { l.wires.push(l.draft); touched(); listWires() }
      start = l.draft = null
    }
    drawWires()
    return true
  }
  const paint = (x, y) => {
    for (let cell = 0; cell < COLUMNS * ROWS; cell++) {
      if (Math.hypot(cell % COLUMNS + 0.5 - x * COLUMNS, Math.floor(cell / COLUMNS) + 0.5 - y * ROWS) <= brush) erase ? l.ignored.add(cell) : l.ignored.delete(cell)
    }
    touched(); drawZone()
  }
  const size = () => layer.viewBox.baseVal
  const drawZone = () => {
    const w = size().width / COLUMNS, h = size().height / ROWS
    let path = ''
    for (const cell of l.ignored) {
      const [cx, cy] = turn((cell % COLUMNS + 0.5) / COLUMNS, (Math.floor(cell / COLUMNS) + 0.5) / ROWS)
      path += `M${cx * size().width - w / 2} ${cy * size().height - h / 2}h${w}v${h}h${-w}z`
    }
    zoneLayer.replaceChildren(shape('path', { d: path || 'M0 0', fill: l.mode === 'zone' ? '#b3261e99' : '#00000080' }))
  }
  const drawWires = () => {
    const { width, height } = size(), unit = height / Math.max(200, stage.clientHeight) / l.scale
    wireLayer.replaceChildren()
    ;[...l.wires, l.draft].forEach((wire, index) => {
      if (!wire) return
      const [ax, ay] = turn(wire.ends[0], wire.ends[1]), [bx, by] = turn(wire.ends[2], wire.ends[3])
      const x1 = ax * width, y1 = ay * height, x2 = bx * width, y2 = by * height
      const put = (kind, values, text) => wireLayer.append(shape(kind, values, text))
      put('line', { x1, y1, x2, y2, stroke: '#000', 'stroke-width': 6 * unit }); put('line', { x1, y1, x2, y2, stroke: '#ffd54f', 'stroke-width': 3 * unit })
      const mx = (x1 + x2) / 2, my = (y1 + y2) / 2, long = Math.hypot(x2 - x1, y2 - y1) || 1
      /* The side where "forward" ends is the other one if the picture is turned over once. */
      const sign = flipX !== flipY ? -1 : 1, nx = -(y2 - y1) / long * sign, ny = (x2 - x1) / long * sign
      const arrow = side => {
        const dx = nx * side, dy = ny * side, tip = [mx + dx * 34 * unit, my + dy * 34 * unit], back = [mx + dx * 22 * unit, my + dy * 22 * unit]
        put('line', { x1: mx, y1: my, x2: back[0], y2: back[1], stroke: '#ffd54f', 'stroke-width': 3 * unit })
        put('polygon', { points: `${tip} ${back[0] - dy * 8 * unit},${back[1] + dx * 8 * unit} ${back[0] + dy * 8 * unit},${back[1] - dx * 8 * unit}`, fill: '#ffd54f' })
      }
      if (wire.way !== 'BACK') arrow(1)
      if (wire.way !== 'FORWARD') arrow(-1)
      put('text', { x: x1, y: y1 - 6 * unit, fill: '#ffd54f', 'font-size': 16 * unit, 'paint-order': 'stroke', stroke: '#000', 'stroke-width': 3 * unit }, String(index + 1))
    })
  }
  const drawObjects = () => {
    boxLayer.replaceChildren()
    if (!showObjects.querySelector('input').checked) return
    for (const seen of l.objects) drawBox(boxLayer, seen.box.map(edge => edge / 1000), `${seen.name} ${seen.score} %`, seen.counts ? '#6de8a0' : '#b8b3c2', l.scale)
  }
  l.redraw = () => { drawZone(); drawWires(); drawObjects() }

  /* Sharp pictures are much more work, so by default they are only fetched when they show more. */
  let sharp = null
  const quality = choice('Picture', 'quality', [['auto', 'sharp when zoomed in'], ['light', 'always light'], ['sharp', 'always sharp']], 'auto')
  l.connect = again => {
    const mode = quality.querySelector('select').value, want = mode === 'sharp' || (mode === 'auto' && (l.scale > 1.6 || (!!sharp && l.scale > 1.2)))
    if (want === sharp && !again) return
    sharp = want; l.asked = Date.now(); l.came = false
    picture.src = `/cameras/${camera.id}/live?sharp=${want ? 1 : 0}&${Date.now()}`
  }
  l.stop = () => { sharp = null; picture.removeAttribute('src') }
  picture.onerror = () => { if (picture.getAttribute('src')) { l.failed = Date.now(); message.hidden = false } }
  picture.onload = () => { l.came = true; l.failed = 0 }
  let settle
  const view = zoomable(stage, content, { draw, changed: scale => { l.scale = scale; zoomer && zoomer.show(scale); l.redraw(); clearTimeout(settle); settle = setTimeout(() => live === l && !document.hidden && l.connect(), 500) } })
  const zoomer = zoomButtons(view, stage)
  quality.onchange = () => l.connect()
  l.tick = async () => {
    try {
      const now = await get(`/cameras/${camera.id}/now`)
      if (live !== l) return
      l.objects = now.objects
      state.textContent = now.state; state.className = now.recording ? 'good' : 'bad'
      looking.hidden = now.looking || !detect.querySelector('input').checked
      if (picture.naturalWidth) {
        l.came = true
        const before = layer.getAttribute('viewBox')
        fitLayer(layer, stage, picture.naturalWidth, picture.naturalHeight); fitLayer(boxLayer, stage, picture.naturalWidth, picture.naturalHeight)
        if (before !== layer.getAttribute('viewBox')) l.redraw()
      }
      message.hidden = l.came && !l.failed
      message.textContent = l.failed ? `No live picture. The camera is ${now.state}. Trying again…` : 'Connecting…'
      if (l.failed && Date.now() - l.failed > 5000) { l.failed = 0; l.connect(true) }
      drawObjects()
    } catch (e) { /* The page says elsewhere that the server is gone. */ }
  }

  /* What can be changed. */
  const showObjects = tick('Show objects', 'showObjects', true), looking = make('p', 'Objects show up here a few seconds after detection starts.', 'soft')
  showObjects.onchange = drawObjects
  const photo = button('Save photo', () => {
    if (!picture.naturalWidth) return
    const canvas = make('canvas'); canvas.width = picture.naturalWidth; canvas.height = picture.naturalHeight
    canvas.getContext('2d').drawImage(picture, 0, 0); savePicture(canvas, camera.name, Date.now())
  })
  const bar = make('div', '', 'bar'); bar.append(...zoomer.all, photo, quality, showObjects)

  const setMode = mode => {
    l.mode = l.mode === mode ? '' : mode
    zoneButton.setAttribute('aria-pressed', l.mode === 'zone'); wireButton.setAttribute('aria-pressed', l.mode === 'wire')
    stage.classList.toggle('drawing', !!l.mode); zoneTools.hidden = l.mode !== 'zone'; wireTools.hidden = l.mode !== 'wire'
    drawZone(); if (l.mode) stage.scrollIntoView({ block: 'nearest' })
  }
  const zoneButton = button('Trigger zone', () => setMode('zone'), 'tool'), wireButton = button('Trip wires', () => setMode('wire'), 'tool')
  const zoneTools = make('div', '', 'tools'), wireTools = make('div', '', 'tools'), wireList = make('div')
  const pen = choice('Draw where to', 'pen', [['watch', 'trigger'], ['ignore', 'ignore']], 'watch'), width = choice('Brush', 'brush', [[1.3, 'small'], [3, 'large']], 1.3)
  pen.onchange = () => { erase = pen.querySelector('select').value === 'ignore' }; width.onchange = () => { brush = Number(width.querySelector('select').value) }
  const all = on => { l.ignored = new Set(on ? [] : Array(COLUMNS * ROWS).keys()); touched(); drawZone() }
  zoneTools.append(make('p', 'Red parts are ignored. To trigger only in one place, choose “Ignore everything” and then draw where to trigger. An object counts by where it touches the ground.', 'soft'),
    pen, width, button('Trigger everywhere', () => all(true)), button('Ignore everything', () => { all(false); pen.querySelector('select').value = 'watch'; pen.onchange() }))
  const listWires = () => {
    wireList.replaceChildren(...l.wires.map((wire, index) => {
      const way = choice(`Line ${index + 1} triggers`, 'way', [['BOTH', 'in both directions'], ['FORWARD', 'in one direction'], ['BACK', 'in the other direction']], wire.way)
      way.onchange = () => { wire.way = way.querySelector('select').value; touched(); drawWires() }
      return row(way, button('Remove', () => { l.wires.splice(index, 1); touched(); listWires(); drawWires() }))
    }))
  }
  wireTools.append(make('p', 'Draw a line over the picture. Once there is one, objects trigger only when they cross it. The arrows show the directions.', 'soft'), wireList)

  const detect = tick('Detect objects', 'detect', camera.detect), fields = lookFields(look), what = make('details')
  what.append(make('summary', 'What to detect, faces and license plates'), detect, fields)
  what.addEventListener('change', () => { fields.hidden = false; touched() })
  const note = text => { saved.textContent = text; saved.className = 'bad' }
  const touched = () => { l.dirty = true; saving.hidden = false; saved.textContent = 'Not saved yet'; saved.className = '' }
  const save = button('Save', async () => {
    save.disabled = true; saved.textContent = 'Saving…'; saved.className = ''
    try {
      const zone = l.ignored.size ? Array.from({ length: COLUMNS * ROWS }, (_, cell) => l.ignored.has(cell) ? '0' : '1').join('') : ''
      await send('PUT', `/cameras/${camera.id}/watching`, { ...fields.value(), detect: detect.querySelector('input').checked, zone, wires: l.wires.map(wire => [...wire.ends.map(end => end.toFixed(4)), wire.way].join()) })
      l.dirty = false; saved.textContent = 'Saved. Recording starts anew with these settings, which takes a few seconds.'
      if (l.mode) setMode(l.mode)
      setTimeout(() => { if (!l.dirty) saving.hidden = true }, 6000)
    } catch (e) { note(e.message) }
    save.disabled = false; refresh()
  }, '')
  saving.append(save, button('Undo changes', () => { l.dirty = false; reopenLive() }), saved); saving.hidden = true; saved.setAttribute('role', 'status')
  const tools = make('div', '', 'bar'); tools.append(zoneButton, wireButton)
  const head = make('div', '', 'bar'), title = make('h2', camera.name)
  head.append(button('← All cameras', () => leaveLive()), title, state, button('Recordings', () => leaveLive() && openRecordings(camera.id)))
  $('live').replaceChildren(head, stage, bar, looking, tools, zoneTools, wireTools, what, saving)
  if (camera.fromPhone) $('live').append(make('p', 'This camera came from a phone. If you change its zones or detection in the app later, those replace the ones here.', 'soft'))
  zoneTools.hidden = wireTools.hidden = looking.hidden = true
  $('live').hidden = false; $('cameraList').hidden = true
  listWires(); l.redraw(); l.connect(); l.tick(); l.timer = setInterval(l.tick, 350); stage.focus({ preventScroll: true })
}
function closeLive() {
  if (!live) return
  clearInterval(live.timer); live.stop(); live = null
  $('live').replaceChildren(); $('live').hidden = true; $('cameraList').hidden = false
}
function leaveLive() {
  if (live && live.dirty && !confirm('Leave without saving your changes?')) return false
  closeLive()
  return true
}
async function reopenLive() {
  const id = live.camera.id, setup = await get('/setup')
  openLive(setup.cameras.find(camera => camera.id === id), setup.detection.cameras[id] || NO_LOOK)
}
/* The camera is left alone while nobody can see its picture. */
function pauseLive() {
  if (!live) return
  const seen = !document.hidden && !$('camerasPanel').hidden
  clearInterval(live.timer)
  if (seen) { live.connect(true); live.timer = setInterval(live.tick, 350) } else live.stop()
}
document.addEventListener('visibilitychange', pauseLive); document.addEventListener('tab', pauseLive)
window.addEventListener('beforeunload', event => { if (live && live.dirty) event.preventDefault() })

const stamp = ms => { const d = new Date(ms - new Date(ms).getTimezoneOffset() * 60000).toISOString(); return `${d.slice(0, 10)} ${d.slice(11, 19).replaceAll(':', '.')}` }
function download(address, name) { const link = make('a'); link.href = address; link.download = name; document.body.append(link); link.click(); link.remove() }
function savePicture(canvas, name, time) {
  canvas.toBlob(blob => { const address = URL.createObjectURL(blob); download(address, `${name} ${stamp(time)}.jpg`); setTimeout(() => URL.revokeObjectURL(address), 60000) }, 'image/jpeg', 0.95)
}
