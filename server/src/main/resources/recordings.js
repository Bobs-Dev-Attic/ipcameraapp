/* Plays what was recorded. The files are about a minute long each; here they are one long day. */
const player = (() => {
  const video = $('playVideo'), stage = $('playStage'), content = $('playContent'), layer = $('playLayer'), line = $('timeline')
  const LEAD = 3000, HOUR = 3600e3
  let camera = null, day = 0, pieces = [], starts = {}, index = -1, events = [], marks = new Map(), marksFor = '', converting = false
  let window_ = [0, 1], pick = [null, null], scale = 1, rewinding = null, wanted = null, frame = 1 / 25, loads = 0, note = ''

  const zone = value => String(value).padStart(2, '0')
  const words = (ms, exact) => { const d = new Date(ms); return `${zone(d.getHours())}:${zone(d.getMinutes())}:${zone(d.getSeconds())}` + (exact ? '.' + Math.floor(d.getMilliseconds() / 100) : '') }
  const dayEnd = () => { const d = new Date(day); d.setDate(d.getDate() + 1); return +d }
  /* The name of a file only has the second it began, but its end is exact. */
  const startOf = i => starts[pieces[i][0]] ?? pieces[i][0] + 500
  const now = () => wanted ?? (index >= 0 && pieces[index] ? startOf(index) + video.currentTime * 1000 : null)
  const view = zoomable(stage, content, { changed: s => { scale = s; zoomer && zoomer.show(s); drawMarks() } })
  const zoomer = zoomButtons(view, stage)
  $('playZoom').append(...zoomer.all)

  const say = text => { note = text; $('playNote').textContent = text }
  function load(i, at, play) {
    index = i
    const piece = pieces[i], mine = ++loads
    wanted = at
    video.src = converting ? `/converted/${camera.id}/${piece[0]}` : `/recordings/${camera.id}/${piece[0]}`
    if (converting) say('Converting this minute, because the browser cannot play the camera’s format (H.265). This takes a few seconds…')
    video.onloadedmetadata = () => {
      if (mine !== loads) return
      if (!video.videoWidth) return cannotPlay()
      if (converting) { say(''); ahead(i + 1) }
      const exact = piece[1] - video.duration * 1000
      if (Math.abs(exact - piece[0]) < 3000) starts[piece[0]] = exact
      fitLayer(layer, stage, video.videoWidth, video.videoHeight)
      video.style.transform = `scale(${camera.flipHorizontal ? -1 : 1}, ${camera.flipVertical ? -1 : 1})`
      video.currentTime = between((at - startOf(i)) / 1000, 0, Math.max(0, video.duration - 0.05))
      wanted = null
      setSpeed()
      if (play) video.play().catch(() => {})
      loadMarks(); draw()
    }
  }
  /* The next minute is made ready while this one plays. */
  function ahead(i) { if (pieces[i]) fetch(`/converted/${camera.id}/${pieces[i][0]}`, { headers: { Range: 'bytes=0-0' } }).catch(() => {}) }
  async function cannotPlay() {
    const mine = loads, at = wanted ?? now(), playing = true
    try {
      const reply = await fetch(video.getAttribute('src'), { headers: { Range: 'bytes=0-0' } })
      if (mine !== loads) return
      if (!reply.ok) return say((await reply.json()).error)
      if (converting) return say('This recording cannot be played.')
      converting = true; load(index, at, playing)
    } catch (e) { say('The server does not answer.') }
  }
  video.onerror = () => { if (video.getAttribute('src')) cannotPlay() }

  /* Goes to a time, or to the next one that was recorded. */
  function seek(time, play = !video.paused) {
    if (!pieces.length) return
    let i = pieces.findIndex((_, n) => endOf(n) > time)
    if (i < 0) { i = pieces.length - 1; time = endOf(i) - 1000 }
    time = Math.max(time, pieces[i][0])
    if (i === index && wanted === null && video.readyState) { video.currentTime = between((time - startOf(i)) / 1000, 0, Math.max(0, video.duration - 0.05)); if (play) video.play().catch(() => {}); draw() }
    else load(i, time, play)
  }
  const endOf = i => pieces[i][1]
  video.onended = () => {
    if (rewinding) return
    if (pick.playing) return stopPick()
    if (index + 1 < pieces.length) load(index + 1, pieces[index + 1][0], true)
    else say('That was the newest finished recording. A new one is ready every minute.')
  }
  video.onplay = video.onpause = () => { $('playPause').textContent = video.paused ? '▶ Play' : '❚❚ Pause'; if (!video.paused && note.startsWith('That was')) say('') }
  function stopRewind() { if (rewinding) { clearInterval(rewinding); rewinding = null; $('playBack').setAttribute('aria-pressed', false) } }
  function toggle() {
    stopRewind()
    if (video.paused && index === pieces.length - 1 && video.ended) return seek(now() - 10000, true)
    video.paused ? video.play().catch(() => {}) : video.pause()
  }
  /* Browsers cannot play backwards, so this jumps back in small steps. */
  function rewind() {
    if (rewinding) return stopRewind()
    video.pause(); $('playBack').setAttribute('aria-pressed', true)
    let at = now(), last = performance.now()
    rewinding = setInterval(() => {
      const time = performance.now()
      if (video.seeking || wanted !== null) { last = time; return }
      at -= (time - last) * Math.max(1, speed()); last = time
      if (at <= pieces[0][0]) { seek(pieces[0][0], false); return stopRewind() }
      const i = pieces.findLastIndex(piece => piece[0] <= at)
      if (at > endOf(i)) at = endOf(i) - 200
      seek(at, false)
    }, 120)
  }
  const speed = () => Number($('playSpeed').value)
  function setSpeed() { video.defaultPlaybackRate = video.playbackRate = speed() }
  $('playSpeed').onchange = setSpeed

  /* Which picture is shown is only known from this. */
  let shownTime = 0
  function onFrame(_, info) {
    const step = info.mediaTime - shownTime
    if (!video.paused && step > 0.005 && step < 0.5) frame = Math.min(step, frame * 1.5)
    shownTime = info.mediaTime
    video.requestVideoFrameCallback(onFrame)
  }
  if (video.requestVideoFrameCallback) video.requestVideoFrameCallback(onFrame)
  const settled = () => new Promise(done => { const wait = setTimeout(done, 1500); video.addEventListener('seeked', () => requestAnimationFrame(() => requestAnimationFrame(() => { clearTimeout(wait); done() })), { once: true }) })
  let stepping = false
  async function step(way) {
    stopRewind(); video.pause()
    if (stepping || index < 0) return
    stepping = true
    try {
      const from = shownTime
      for (let tries = 1; tries <= 12 && shownTime === from; tries++) {
        const to = way > 0 ? from + frame * (0.5 + tries * 0.5) : from - 0.002 - frame * (tries - 1) * 0.5
        if (to < 0 && index > 0) { seek(endOf(index - 1) - 60, false); break }
        if (to >= video.duration && index + 1 < pieces.length) { seek(pieces[index + 1][0], false); break }
        const ready = settled(); video.currentTime = between(to, 0, video.duration); await ready
      }
    } finally { stepping = false; draw() }
  }

  /* Detections. Each is shown from a little before. */
  const kind = () => $('playKind').value
  const chosen = () => events.filter(event => !kind() || event.label.split(', ').includes(kind()))
  function jump(way) {
    stopRewind()
    const at = now(), list = chosen()
    if (at === null || !list.length) return
    const event = way > 0 ? list.find(e => e.time - LEAD > at + 700) : list.findLast(e => e.time - LEAD < at - 2000)
    if (event) show(event); else say(way > 0 ? 'There is no later detection on this day.' : 'There is no earlier detection on this day.')
  }
  function show(event) { say(''); stopPick(false); seek(event.time - LEAD, true); if (event.time < window_[0] || event.time > window_[1]) center(event.time) }

  /* Where objects were, as the server noted it. */
  async function loadMarks() {
    if (index < 0 || !$('playMarks').checked) return
    const key = `${camera.id} ${pieces[index][0]} ${pieces.length}`
    if (key === marksFor) return
    marksFor = key
    const reply = await fetch(`/recordings/${camera.id}/marks?from=${pieces[index][0] - 15000}&to=${pieces[index][1] + 15000}`).catch(() => null)
    if (!reply || !reply.ok || key !== marksFor) return
    marks = new Map()
    for (const text of (await reply.text()).split('\n')) {
      const [time, id, name, ...box] = text.split(',')
      if (!time) continue
      if (!marks.has(id)) marks.set(id, [])
      marks.get(id).push({ time: Number(time), name, box: name && box.map(edge => edge / 1000) })
    }
    drawMarks()
  }
  function drawMarks() {
    layer.replaceChildren()
    const at = now()
    if (at === null || !$('playMarks').checked || !layer.closest) return
    for (const track of marks.values()) {
      const i = track.findLastIndex(mark => mark.time <= at), one = track[i], next = track[i + 1]
      if (!one || !one.name || at - one.time > 6000) continue
      const near = next && next.name && next.time - one.time < 1200 ? (at - one.time) / (next.time - one.time) : 0
      drawBox(layer, one.box.map((edge, n) => near ? edge + (next.box[n] - edge) * near : edge), one.name, '#6de8a0', scale)
    }
  }
  $('playMarks').onchange = () => { marksFor = ''; loadMarks(); drawMarks() }

  /* The timeline. */
  const COLORS = [[/flagged|plate|face/, '#ff80ab'], [/person/, '#6de8a0'], [/car|truck|bus|motorcycle|bicycle/, '#80d8ff'], [/dog|cat|bird|horse|cow|sheep|bear/, '#ffd54f'], [/motion/, '#8f8999']]
  const colorOf = event => (COLORS.find(([words]) => words.test(event.label)) || [0, '#d0bcff'])[1]
  const xOf = time => (time - window_[0]) / (window_[1] - window_[0]) * line.clientWidth
  const timeAt = x => window_[0] + between(x / line.clientWidth, 0, 1) * (window_[1] - window_[0])
  function setWindow(from, length) {
    length = between(length, 60e3, dayEnd() - day); from = between(from, day, dayEnd() - length)
    window_ = [from, from + length]; draw()
  }
  function center(time, length = window_[1] - window_[0]) { setWindow(time - length / 2, length) }
  function draw() {
    const width = line.clientWidth, height = line.clientHeight, dense = devicePixelRatio || 1
    if (!width || !camera) return
    if (line.width !== Math.round(width * dense)) { line.width = width * dense; line.height = height * dense }
    const c = line.getContext('2d'); c.setTransform(dense, 0, 0, dense, 0, 0); c.clearRect(0, 0, width, height)
    c.fillStyle = '#4a4458'
    for (const [from, to] of pieces) if (to > window_[0] && from < window_[1]) c.fillRect(xOf(from), 24, Math.max(1, xOf(to) - xOf(from) + 0.7), 30)
    const span = window_[1] - window_[0], step = [10e3, 30e3, 60e3, 300e3, 600e3, 1800e3, HOUR, 2 * HOUR, 3 * HOUR, 6 * HOUR].find(s => width * s / span > 62) || 6 * HOUR
    c.font = '12px "Segoe UI", system-ui, sans-serif'; c.textAlign = 'center'
    for (let time = day + Math.ceil((window_[0] - day) / step) * step; time <= window_[1]; time += step) {
      const x = xOf(time); c.fillStyle = '#5c5766'; c.fillRect(x, 18, 1, 40); c.fillStyle = '#b8b3c2'
      if (x > 20 && x < width - 20) c.fillText(words(time).slice(0, step < 60e3 ? 8 : 5), x, 13)
    }
    for (const event of chosen()) if (event.time >= window_[0] && event.time <= window_[1]) { c.fillStyle = colorOf(event); c.fillRect(xOf(event.time) - 1.5, 28, 3, 22) }
    if (pick[0] !== null || pick[1] !== null) {
      const a = xOf(pick[0] ?? pick[1]), b = xOf(pick[1] ?? pick[0])
      c.fillStyle = '#d0bcff40'; c.fillRect(a, 20, b - a, 38); c.fillStyle = '#d0bcff'; c.fillRect(a - 2, 20, 4, 38); c.fillRect(b - 2, 20, 4, 38)
    }
    const at = now()
    if (at !== null) { c.fillStyle = '#fff'; c.fillRect(xOf(at) - 1, 16, 2, 46); c.beginPath(); c.arc(xOf(at), 62, 5, 0, 7); c.fill() }
    $('playClock').textContent = at === null ? '' : words(at, true)
    line.setAttribute('aria-valuemin', 0); line.setAttribute('aria-valuemax', 86400); line.setAttribute('aria-valuenow', at === null ? 0 : Math.round((at - day) / 1000)); line.setAttribute('aria-valuetext', at === null ? 'nothing' : words(at))
  }
  let drag = null
  line.onpointerdown = event => {
    if (event.button || !pieces.length) return
    line.setPointerCapture(event.pointerId); stopRewind(); stopPick(false)
    const x = event.offsetX, edge = [0, 1].find(n => pick[n] !== null && Math.abs(xOf(pick[n]) - x) < 7)
    drag = { edge, play: !video.paused, last: 0 }
    if (edge === undefined) { video.pause(); seek(timeAt(x), false) }
  }
  line.onpointermove = event => {
    if (!drag) return
    const time = timeAt(event.offsetX)
    if (drag.edge !== undefined) { setPick(drag.edge, time); return }
    drag.time = time
    if (Date.now() - drag.last > 150 && !video.seeking) { drag.last = Date.now(); drag.time = null; seek(time, false) }
  }
  line.onpointerup = line.onpointercancel = () => {
    if (!drag) return
    const { edge, time, play } = drag; drag = null
    if (edge === undefined) { if (time) seek(time, play); else if (play) video.paused && (wanted === null ? video.play().catch(() => {}) : load(index, wanted, true)) }
  }
  line.addEventListener('wheel', event => {
    event.preventDefault()
    const time = timeAt(event.offsetX), length = window_[1] - window_[0]
    if (event.shiftKey || Math.abs(event.deltaX) > Math.abs(event.deltaY)) return setWindow(window_[0] + (event.deltaX || event.deltaY) / line.clientWidth * length, length)
    const next = between(length * Math.exp(event.deltaY * 0.0015), 60e3, dayEnd() - day)
    setWindow(time - (time - window_[0]) * next / length, next)
  }, { passive: false })
  $('playSpan').onchange = () => { const length = Number($('playSpan').value); if (length) center(now() ?? day + 12 * HOUR, length); $('playSpan').value = '' }
  new ResizeObserver(draw).observe(line)

  /* A part to export. */
  function setPick(n, time) {
    pick[n] = time
    if (pick[0] !== null && pick[1] !== null && pick[0] > pick[1]) { if (n === 0) pick[1] = null; else pick[0] = null }
    showPick(); draw()
  }
  function showPick() {
    const both = pick[0] !== null && pick[1] !== null, length = both ? Math.round((pick[1] - pick[0]) / 1000) : 0
    $('pickText').textContent = both ? `${words(pick[0])} to ${words(pick[1])}, ${length >= 60 ? Math.floor(length / 60) + ' min ' : ''}${length % 60} s` : pick[0] !== null ? `From ${words(pick[0])}. Now go to the end and choose “End here”.` : pick[1] !== null ? `Until ${words(pick[1])}. Now go to the start and choose “Start here”.` : 'Go to where the clip should begin and choose “Start here”.'
    $('pickPlay').disabled = $('export').disabled = !both
    $('pickClear').hidden = pick[0] === null && pick[1] === null
  }
  function stopPick(pause = true) { if (pick.playing) { pick.playing = false; if (pause) video.pause() } }
  $('pickStart').onclick = () => now() !== null && setPick(0, now())
  $('pickEnd').onclick = () => now() !== null && setPick(1, now())
  $('pickClear').onclick = () => { pick = [null, null]; showPick(); draw() }
  $('pickPlay').onclick = () => { stopRewind(); seek(pick[0], true); pick.playing = true }
  $('export').onclick = async () => {
    const convert = $('exportConvert').checked, name = `${camera.name} ${stamp(pick[0])}.mp4`
    $('export').disabled = true; $('exported').className = ''; $('exported').textContent = convert ? 'Converting. This can take about as long as the clip…' : 'Making the clip…'
    try {
      const { id } = await send('POST', '/exports', { camera: camera.id, from: Math.round(pick[0]), to: Math.round(pick[1]), convert })
      download(`/exports/${id}?name=${encodeURIComponent(name)}`, name)
      $('exported').textContent = `${name} is in your downloads.`
    } catch (e) { $('exported').textContent = e.message; $('exported').className = 'bad' }
    showPick()
  }
  $('playPhoto').onclick = () => {
    if (!video.videoWidth) return
    const canvas = make('canvas'), c = canvas.getContext('2d'); canvas.width = video.videoWidth; canvas.height = video.videoHeight
    c.translate(camera.flipHorizontal ? canvas.width : 0, camera.flipVertical ? canvas.height : 0); c.scale(camera.flipHorizontal ? -1 : 1, camera.flipVertical ? -1 : 1)
    c.drawImage(video, 0, 0); savePicture(canvas, camera.name, now())
  }

  const actions = {
    playPause: toggle, playBack: rewind, playLess: () => { stopRewind(); seek(now() - 10000) }, playMore: () => { stopRewind(); seek(now() + 10000) },
    playPrevious: () => step(-1), playNext: () => step(1), playBefore: () => jump(-1), playAfter: () => jump(1),
  }
  for (const [id, action] of Object.entries(actions)) $(id).onclick = () => pieces.length && action()
  $('recordingsPanel').addEventListener('keydown', event => {
    if (event.target.closest('input, select, summary, a') || event.ctrlKey || event.altKey || event.metaKey) return
    if (event.key === ' ' && event.target.closest('button')) return
    const id = { ' ': 'playPause', k: 'playPause', j: 'playBack', ',': 'playPrevious', '.': 'playNext', ArrowLeft: 'playLess', ArrowRight: 'playMore', n: 'playAfter', p: 'playBefore', i: 'pickStart', o: 'pickEnd' }[event.key]
    if (!id) return
    event.preventDefault(); $(id).click()
  })
  $('playSound').onchange = () => { video.muted = !$('playSound').checked }
  $('playGo').onsubmit = event => {
    event.preventDefault()
    const [h, m, s = 0] = $('playTime').value.split(':').map(Number)
    if (Number.isNaN(h)) return
    const time = new Date(day); time.setHours(h, m, s); stopRewind(); say(''); stopPick(false); seek(+time, true); center(+time)
  }

  /* What there is on a day. */
  async function fetchDay() {
    const [list, found] = await Promise.all([get(`/recordings/${camera.id}?from=${day}&to=${dayEnd()}`), get(`/events?camera=${camera.id}&from=${day}&to=${dayEnd()}`)])
    /* One that began before midnight belongs to both days. */
    return [list, found.events.reverse()]
  }
  let asked = 0, listed = ''
  async function open(at = null, play = false) {
    const mine = ++asked
    stopRewind(); stopPick(false); video.pause(); video.removeAttribute('src'); video.load()
    loads++; index = -1; wanted = null; starts = {}; pieces = []; events = []; marks = new Map(); marksFor = ''; pick = [null, null]; say(''); showPick(); $('exported').textContent = ''
    drawMarks(); setWindow(day, dayEnd() - day); listEvents()
    try { const found = await fetchDay(); if (mine !== asked) return; [pieces, events] = found } catch (e) { return say(e.message) }
    for (const id of [...Object.keys(actions), 'pickStart', 'pickEnd', 'playPhoto']) $(id).disabled = !pieces.length
    fillKinds(); listEvents()
    if (!pieces.length) { say('Nothing was recorded on this day, or it was deleted.'); return draw() }
    const last = events.findLast(event => event.time < endOf(pieces.length - 1))
    load(...(() => { const time = at ?? (last ? last.time - LEAD : pieces[pieces.length - 1][0]), i = pieces.findIndex((_, n) => endOf(n) > time); return i < 0 ? [pieces.length - 1, pieces[pieces.length - 1][0]] : [i, Math.max(time, pieces[i][0])] })(), play)
    if (at !== null) center(at, HOUR); draw()
  }
  function fillKinds() {
    const before = kind(), names = [...new Set(events.flatMap(event => event.label.split(', ')))].sort()
    $('playKind').replaceChildren(...[['', 'all detections'], ...names.map(name => [name, name])].map(([value, text]) => { const option = make('option', text); option.value = value; return option }))
    $('playKind').value = names.includes(before) ? before : ''
  }
  function listEvents() {
    const list = chosen(), key = JSON.stringify([camera && camera.id, list.map(event => [event.id, event.message])])
    if (key === listed) return
    listed = key
    $('playEvents').replaceChildren(...list.slice(-200).reverse().map(event => {
      const one = make('button'), picture = make('img')
      one.type = 'button'; picture.src = `/events/${event.id}/photo`; picture.alt = ''; picture.loading = 'lazy'
      one.append(picture, make('div', words(event.time)), make('div', event.message, 'soft')); one.onclick = () => { show(event); stage.scrollIntoView({ block: 'nearest' }) }
      return one
    }))
    $('playNone').textContent = list.length ? '' : 'No detections on this day.'
  }
  $('playKind').onchange = () => { listEvents(); draw() }
  const setDay = date => { const d = new Date(date); d.setHours(0, 0, 0, 0); day = +d; $('playDay').value = stamp(day).slice(0, 10); $('playDay').max = stamp(Date.now()).slice(0, 10); $('dayAfter').disabled = dayEnd() > Date.now() }
  const move = days => { const d = new Date(day); d.setDate(d.getDate() + days); setDay(d); open() }
  $('dayBefore').onclick = () => move(-1); $('dayAfter').onclick = () => move(1)
  $('playDay').onchange = () => { if ($('playDay').value) { setDay($('playDay').value + 'T00:00'); open() } }
  let cameras = []
  $('playCamera').onchange = () => { choose($('playCamera').value); open(now()) }
  const choose = id => { camera = cameras.find(one => one.id === id) || cameras[0]; converting = false; if (camera) $('playCamera').value = camera.id }

  const seen = () => !$('recordingsPanel').hidden
  document.addEventListener('tab', () => { if (!seen()) { stopRewind(); video.pause() } else if (camera && !day) { setDay(Date.now()); open() } else draw() })
  /* Today grows. */
  setInterval(async () => {
    if (!camera || !seen() || dayEnd() < Date.now() || document.hidden) return
    const mine = asked
    try {
      const [list, found] = await fetchDay()
      if (mine !== asked) return
      const file = index >= 0 ? pieces[index][0] : null, first = !pieces.length && list.length
      pieces = list; events = found
      if (first) return open()
      const i = pieces.findIndex(piece => piece[0] === file)
      if (i >= 0) index = i
      fillKinds(); listEvents(); draw()
    } catch (e) { /* The page says elsewhere that the server is gone. */ }
  }, 15000)
  const paint = () => {
    requestAnimationFrame(paint)
    if (!seen() || (video.paused && !rewinding)) return
    if (pick.playing && now() >= pick[1]) stopPick()
    const at = now()
    if (!drag && at > window_[1] && at < dayEnd()) setWindow(at - (window_[1] - window_[0]) * 0.05, window_[1] - window_[0])
    draw(); drawMarks()
  }
  video.onseeked = () => { draw(); drawMarks() }
  paint(); showPick()

  return {
    setCameras(list) {
      const same = JSON.stringify(list.map(c => [c.id, c.name])) === JSON.stringify(cameras.map(c => [c.id, c.name]))
      cameras = list
      if (camera) camera = list.find(one => one.id === camera.id) || camera
      if (same) return
      $('playCamera').replaceChildren(...list.map(one => { const option = make('option', one.name); option.value = one.id; return option }))
      $('noRecordings').hidden = !!list.length; $('playAll').hidden = !list.length
      choose(camera ? camera.id : '')
      if (camera && !day && seen()) { setDay(Date.now()); open() }
    },
    show(id, time) { choose(id); setDay(time ?? Date.now()); open(time ?? null, time !== undefined) },
  }
})()
/* From the other tabs. With a time, it plays from there. */
function openRecordings(id, time) { player.show(id, time); goTo($('recordingsTab')) }
