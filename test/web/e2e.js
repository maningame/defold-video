#!/usr/bin/env node
// Web end-to-end: the example bundle in headless Chromium with real videos, run by test/e2e.sh after the build.
//
//   BUNDLE=<bundle dir> [CHROME=<chrome-headless-shell>] [PORT=8796] node test/web/e2e.js [scenario ...]
//
// Without names every scenario runs. Runs with different PORT (three ports from it) can go at the same time.
//
// Three origins: the page (also a 404, a url that never answers, a video that stops coming in the middle and a sound
// without a picture), a video server with CORS (also a video that is broken for the first request) and one without it.
// The browser runs with the autoplay policy of a real one: sound only after a gesture.

const fs = require('fs')
const os = require('os')
const path = require('path')
const http = require('http')
const { execFileSync } = require('child_process')
const { chromium } = require('playwright-core')

const BUNDLE = process.env.BUNDLE || '/var/tmp/video-test/web/defoldvideo'
const SAMPLE = path.join(__dirname, '..', '..', 'res', 'web', 'media', 'sample.mp4')
const SOUND = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'video-e2e-')), 'sound.mp4')
const PAGE_PORT = parseInt(process.env.PORT || '8796', 10)
const CORS_PORT = PAGE_PORT + 1
const PLAIN_PORT = PAGE_PORT + 2
const DESIGN = { width: 960, height: 640 }
const BUTTONS = { play: 120, strict: 300, close: 480, prefetch: 660, bad: 840 }
const BUTTON_Y = 60

const results = { total: 0, failed: 0 }
const requests = []

function check(title, ok, detail) {
  results.total++
  if (!ok) results.failed++
  console.log(`${ok ? '  ok  ' : 'FAIL  '} ${title}${ok || detail === undefined ? '' : ' — ' + detail}`)
  return ok
}

function findChrome() {
  if (process.env.CHROME) return process.env.CHROME
  const cache = path.join(os.homedir(), '.cache', 'ms-playwright')
  const dirs = fs.readdirSync(cache).filter((name) => name.startsWith('chromium_headless_shell-')).sort()
  return path.join(cache, dirs[dirs.length - 1], 'chrome-headless-shell-linux64', 'chrome-headless-shell')
}

const TYPES = {
  '.html': 'text/html',
  '.js': 'text/javascript',
  '.wasm': 'application/wasm',
  '.json': 'application/json',
  '.mp4': 'video/mp4',
}

// Files with Range support: the browser seeks in videos by ranges
function sendFile(req, res, file, headers) {
  const size = fs.statSync(file).size
  const type = TYPES[path.extname(file)] || 'application/octet-stream'
  const range = /bytes=(\d*)-(\d*)/.exec(req.headers.range || '')

  if (range) {
    const start = range[1] ? parseInt(range[1], 10) : 0
    const end = range[2] ? Math.min(parseInt(range[2], 10), size - 1) : size - 1
    res.writeHead(206, Object.assign({
      'Content-Type': type,
      'Content-Length': end - start + 1,
      'Content-Range': `bytes ${start}-${end}/${size}`,
      'Accept-Ranges': 'bytes',
    }, headers))
    fs.createReadStream(file, { start, end }).pipe(res)
    return
  }

  res.writeHead(200, Object.assign({ 'Content-Type': type, 'Content-Length': size, 'Accept-Ranges': 'bytes' }, headers))
  fs.createReadStream(file).pipe(res)
}

// The first part of the video, then silence: the connection stays open, and nothing more comes
function sendStart(req, res) {
  const data = fs.readFileSync(SAMPLE)
  const cut = Math.floor(data.length * 0.4)
  const range = /bytes=(\d*)-/.exec(req.headers.range || '')
  const start = range && range[1] ? parseInt(range[1], 10) : 0

  if (start >= cut) return

  res.writeHead(206, {
    'Content-Type': 'video/mp4',
    'Content-Length': data.length - start,
    'Content-Range': `bytes ${start}-${data.length - 1}/${data.length}`,
    'Accept-Ranges': 'bytes',
  })
  res.write(data.subarray(start, cut))
}

function servePage(root) {
  return http
    .createServer((req, res) => {
      const url = decodeURIComponent(req.url.split('?')[0])

      if (url === '/hang.mp4') return // never answers
      if (url === '/stall.mp4') return sendStart(req, res)
      if (url === '/sound.mp4') return sendFile(req, res, SOUND, {})

      const file = path.join(root, url.replace(/^\/$/, '/index.html'))
      if (!file.startsWith(root) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) {
        res.writeHead(404)
        res.end()
        return
      }
      sendFile(req, res, file, {})
    })
    .listen(PAGE_PORT, '127.0.0.1')
}

function serveVideo(port, cors) {
  return http
    .createServer((req, res) => {
      requests.push({ port, url: req.url, origin: req.headers.origin || '' })
      const headers = cors ? { 'Access-Control-Allow-Origin': '*' } : {}

      if (req.method === 'OPTIONS') {
        res.writeHead(204, headers)
        res.end()
        return
      }

      // Fails once, then the server is well again
      const is_first = requests.filter((r) => r.url === req.url).length === 1

      if (req.url === '/reset.mp4' && is_first) return req.socket.destroy()

      if (!['/sample.mp4', '/reset.mp4'].includes(req.url.split('?')[0])) {
        res.writeHead(404, headers)
        res.end()
        return
      }

      sendFile(req, res, SAMPLE, headers)
    })
    .listen(port, '127.0.0.1')
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

// ---------------------------------------------------------------------------------------------------------------

class Game {
  constructor(page) {
    this.page = page
    this.lines = []
    this.cursor = 0
    page.on('console', (message) => {
      const text = message.text().trim()
      if (/ERROR|WARNING:SCRIPT|stack traceback/.test(text)) console.log('  engine: ' + text.slice(0, 400))
      const at = text.indexOf('video_example: ')
      if (at >= 0) this.lines.push({ text: text.slice(at + 15), at: Date.now() })
    })
    page.on('pageerror', (error) => console.log('page error:', error.message))
  }

  // Waits for a line after the cursor that matches; moves the cursor past it
  async next(title, pattern, timeout = 8000) {
    const start = Date.now()
    while (Date.now() - start < timeout) {
      for (let i = this.cursor; i < this.lines.length; i++) {
        const match = pattern.exec(this.lines[i].text)
        if (match) {
          this.cursor = i + 1
          check(title, true)
          return { match, at: this.lines[i].at }
        }
      }
      await sleep(30)
    }
    check(title, false, 'not seen; last: ' + JSON.stringify(this.lines.slice(-3).map((line) => line.text)))
    return null
  }

  // Lines after the cursor that match, waiting `ms` first
  async after(ms, pattern) {
    await sleep(ms)
    return this.lines.slice(this.cursor).filter((line) => pattern.test(line.text))
  }

  async point(x, y) {
    return this.page.evaluate(
      ([x, y, w, h]) => {
        const r = document.getElementById('canvas').getBoundingClientRect()
        return { x: r.left + (x * r.width) / w, y: r.top + ((h - y) * r.height) / h }
      },
      [x, y, DESIGN.width, DESIGN.height],
    )
  }

  // Waits for frames of the page: the engine updates once in each
  async frames(count) {
    await this.page.evaluate(async (count) => {
      for (let i = 0; i < count; i++) await new Promise((resolve) => requestAnimationFrame(resolve))
    }, count)
  }

  // The engine reads buttons once a frame: a press shorter than a frame is lost. Presses are held for frames, not for
  // milliseconds, so a busy machine does not lose them
  async click(x, y) {
    const p = await this.point(x, y)
    await this.page.mouse.move(p.x, p.y)
    await this.page.mouse.down()
    await this.frames(3)
    await this.page.mouse.up()
    await this.frames(2)
  }

  async press(name) {
    await this.click(BUTTONS[name], BUTTON_Y)
  }

  async clickEmpty() {
    await this.click(480, 300)
  }

  async pressKey() {
    await this.page.keyboard.down('a')
    await this.frames(3)
    await this.page.keyboard.up('a')
    await this.frames(2)
  }

  // The middle of the video frame as PNG bytes
  async frame() {
    const p = await this.point(480, 360)
    return this.page.screenshot({ clip: { x: p.x - 100, y: p.y - 50, width: 200, height: 100 } })
  }

  async checkAudio(title) {
    const audible = await this.page.waitForFunction(() => {
      const meter = window.__meter
      if (!meter || meter.context.state !== 'running') return false
      const samples = new Float32Array(meter.fftSize)
      meter.getFloatTimeDomainData(samples)
      return samples.some(value => Math.abs(value) > 0.001)
    }, null, { timeout: 1800 }).catch(() => null)
    check(title, !!audible && (await this.element()).muted)
  }

  element() {
    return this.page.evaluate(() => {
      const video = window.__videos && window.__videos[0]
      if (!video) return null
      return {
        src: video.getAttribute('src'),
        time: video.currentTime,
        rate: video.playbackRate,
        muted: video.muted,
        paused: video.paused,
        connected: video.isConnected,
        crossOrigin: video.crossOrigin,
      }
    })
  }
}

async function open(browser, query = '') {
  const context = await browser.newContext({ viewport: DESIGN, deviceScaleFactor: 1 })
  // Catches the <video> of the extension: it never enters the page
  await context.addInitScript(() => {
    const connect = AudioNode.prototype.connect
    AudioNode.prototype.connect = function (...args) {
      if (this instanceof MediaStreamAudioSourceNode && args[0] === this.context.destination) {
        window.__meter = this.context.createAnalyser()
        connect.call(this, window.__meter)
        window.__stream = this.mediaStream
      }
      return connect.apply(this, args)
    }
    window.__videos = []
    if (location.search.includes('no_capture=1')) HTMLMediaElement.prototype.captureStream = undefined
    const create = Document.prototype.createElement
    Document.prototype.createElement = function (name, options) {
      const element = create.call(this, name, options)
      if (String(name).toLowerCase() === 'video') window.__videos.push(element)
      return element
    }
  })
  const page = await context.newPage()
  const game = new Game(page)
  await page.goto(`http://127.0.0.1:${PAGE_PORT}/index.html${query}`)
  await game.next('engine started in texture mode', /^mode texture$/, 20000)
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
  return { context, game }
}

// ---------------------------------------------------------------------------------------------------------------

async function plainPlay(browser) {
  console.log('== play after a click: frames in the texture, sound, end')
  const { context, game } = await open(browser)
  const before = await game.frame()

  await game.press('play')
  await game.next('play', /^play media\/sample\.mp4$/)
  const started = await game.next('started with the size and duration of the video', /^started 640x360 4\.0$/)

  await sleep(300)
  await game.checkAudio('plays through Web Audio with the element muted')
  const first = await game.frame()
  await sleep(400)
  const second = await game.frame()
  check('the frame is drawn from the video', !first.equals(before))
  check('the frame moves', !first.equals(second))

  const element = await game.element()
  check('the video element is not in the page', element && !element.connected)
  check('the video element asks for CORS', element && element.crossOrigin === 'anonymous')

  await game.press('play')
  await game.next('a second play while one is open is refused', /^play refused$/)

  const ended = await game.next('ended', /^ended 4\.0$/, 8000)
  if (started && ended) {
    const seconds = (ended.at - started.at) / 1000
    check('ended after the length of the video', seconds > 3 && seconds < 6, `${seconds} s`)
  }

  const still = await game.frame()
  await sleep(300)
  check('the last frame stays after the end', still.equals(await game.frame()))

  await game.press('close')
  await game.next('closed', /^closed$/)
  check('close takes the source away', (await game.element()).src === null)
  await context.close()
}

async function crossOrigin(browser) {
  console.log('== another origin with and without CORS')
  let { context, game } = await open(browser, `?video=http://127.0.0.1:${CORS_PORT}/sample.mp4`)
  await game.press('play')
  await game.next('plays from an origin with CORS', /^started 640x360/)
  await game.checkAudio('sound from an origin with CORS')
  check('the request carried an Origin', requests.some((r) => r.port === CORS_PORT && r.origin.startsWith('http://127.0.0.1')))
  await game.next('ends', /^ended/, 8000)
  await context.close()

  ;({ context, game } = await open(browser, `?video=http://127.0.0.1:${PLAIN_PORT}/sample.mp4`))
  await game.press('play')
  await game.next('an origin without CORS is an error', /^error (source 4|cors 0)$/)
  check('the session is closed by the error', (await game.element()).src === null)
  await context.close()
}

async function failures(browser) {
  console.log('== 404 and a server that never answers')
  let { context, game } = await open(browser)
  await game.press('bad')
  await game.next('404 is a source error', /^error source 4$/)
  await game.press('play')
  await game.next('a new play works after an error', /^started/)
  await game.press('close')
  await context.close()

  ;({ context, game } = await open(browser, `?video=http://127.0.0.1:${PAGE_PORT}/hang.mp4&timeout=2`))
  await game.press('play')
  const play = await game.next('play of a url that hangs', /^play /)
  const timeout = await game.next('no first frame in 2 s is a timeout', /^error timeout 0$/, 6000)
  if (play && timeout) {
    const seconds = (timeout.at - play.at) / 1000
    check('the timeout keeps its length', seconds > 1.8 && seconds < 3.5, `${seconds} s`)
  }
  await context.close()
}

async function stall(browser) {
  console.log('== the video stops coming in the middle')
  const { context, game } = await open(browser, `?video=http://127.0.0.1:${PAGE_PORT}/stall.mp4&stall=2`)
  await game.press('play')
  const started = await game.next('the start of the video plays', /^started 640x360/)
  const error = await game.next('a video standing still for 2 s is a stall', /^error stall 0$/, 15000)
  if (started && error) {
    const seconds = (error.at - started.at) / 1000
    check('the stall comes after the part that played', seconds > 2.5, `${seconds} s`)
  }
  check('the session is closed by the stall', (await game.element()).src === null)
  await context.close()
}

async function autoplay(browser) {
  console.log('== start without a gesture: muted until the first tap')
  const { context, game } = await open(browser, '?autoplay=1')
  // The state turns muted before the first frame: the browser refuses sound when the video starts
  await game.next('plays muted: the browser refused sound', /^muted true$/, 8000)
  await game.next('starts on load', /^started 640x360/)
  await game.clickEmpty()
  await game.next('the first tap turns the sound on', /^muted false$/, 3000)
  await game.checkAudio('tap enables Web Audio and leaves the element muted')
  await game.press('close')
  await context.close()
}

async function muted(browser) {
  const { context, game } = await open(browser, '?muted=1')
  await game.press('play')
  await game.next('starts without sound', /^started/)
  await game.clickEmpty()
  check('taps keep a muted video silent', (await game.element()).muted &&
    await game.page.evaluate(() => !window.__meter))
  await context.close()
}

async function noCapture(browser) {
  console.log('== no captureStream (Safari, iOS, Firefox): the element plays the sound')
  let { context, game } = await open(browser, '?no_capture=1')
  await game.press('play')
  await game.next('starts without capture', /^started/)
  await sleep(300)
  check('the element plays the sound itself', !(await game.element()).muted &&
    await game.page.evaluate(() => !window.__meter))
  await context.close()

  ;({ context, game } = await open(browser, '?no_capture=1&autoplay=1'))
  await game.next('without a gesture it plays muted', /^muted true$/, 8000)
  await game.next('starts on load without capture', /^started 640x360/)
  await game.clickEmpty()
  await game.next('the first tap turns the sound of the element on', /^muted false$/, 3000)
  check('the element is not muted any more', !(await game.element()).muted)
  await game.press('close')
  await context.close()
}

async function visibility(browser) {
  const { context, game } = await open(browser)
  await game.press('play')
  await game.next('started before hiding the tab', /^started/)
  await game.checkAudio('audible before hiding the tab')
  await game.page.evaluate(() => {
    Object.defineProperty(document, 'hidden', { configurable: true, value: true })
    document.dispatchEvent(new Event('visibilitychange'))
  })
  await sleep(300)
  check('a hidden tab pauses the video and its sound', await game.page.evaluate(() => {
    const samples = new Float32Array(window.__meter.fftSize)
    window.__meter.getFloatTimeDomainData(samples)
    return window.__videos[0].paused && samples.every(value => Math.abs(value) < 0.001)
  }))
  await game.page.evaluate(() => {
    delete document.hidden
    document.dispatchEvent(new Event('visibilitychange'))
  })
  await game.checkAudio('sound returns with the tab')
  await context.close()
}

// A video that ended muted stays on its last frame: the first gesture has no sound to turn on any more
async function gestureAfterEnd(browser) {
  console.log('== the first gesture comes after the end')

  for (const mode of ['', '&strict=1']) {
    for (const gesture of ['clickEmpty', 'pressKey']) {
      const title = `${mode ? 'strict' : 'plain'}, ${gesture === 'pressKey' ? 'key' : 'mouse'}`
      const { context, game } = await open(browser, `?no_capture=1&autoplay=1${mode}`)
      await game.next(`${title}: plays muted`, /^muted true$/)
      await game.next(`${title}: ended`, /^ended 4\.0$/, 12000)
      await game.frames(3)
      const last = await game.frame()
      await game[gesture]()
      await sleep(700)
      const element = await game.element()
      check(`${title}: nothing plays after the end`, element.paused, JSON.stringify(element))
      check(`${title}: the last frame stays`, last.equals(await game.frame()))
      check(`${title}: no events after the end`, (await game.after(0, /^(started|ended|error|muted)/)).length === 0)
      await context.close()
    }
  }
}

// Media keys and the media controls of the browser play the element without asking the extension
async function replayFromOutside(browser) {
  console.log('== a play from outside after the end, the tab hidden and shown again')
  const { context, game } = await open(browser)
  await game.press('play')
  await game.next('ended', /^ended 4\.0$/, 12000)
  await game.frames(3)
  const last = await game.frame()
  await game.page.evaluate(() => { window.__videos[0].play().catch(() => {}) })
  await sleep(700)
  check('the last frame stays', last.equals(await game.frame()))
  check('the element has nothing to play', (await game.element()).src === null && (await game.element()).time === 0)

  await game.page.evaluate(() => {
    window.__videos[0].pause()
    document.dispatchEvent(new Event('visibilitychange'))
  })
  await sleep(300)
  check('a tab shown again does not play it', (await game.element()).paused)

  await game.press('close')
  await game.next('closed', /^closed$/)
  await game.press('play')
  await game.next('a new session plays', /^started 640x360/)
  await game.next('and ends', /^ended 4\.0$/, 12000)
  await context.close()
}

async function soundOnly(browser) {
  console.log('== a sound without a picture is not a view')
  const { context, game } = await open(browser, `?video=http://127.0.0.1:${PAGE_PORT}/sound.mp4&timeout=0`)
  await game.press('play')
  await game.next('play', /^play /)
  const lines = game.cursor
  await game.next('its end is an error, not a view', /^error source 0$/)
  check('it never started', !game.lines.slice(lines).some((line) => /^(started|ended)/.test(line.text)))
  await context.close()
}

// The browser answers play() of the first video when the second one is already open
async function latePromise(browser) {
  console.log('== a late refusal of a closed session')
  const { context, game } = await open(browser, '?no_capture=1')
  await game.page.evaluate(() => {
    const play = HTMLMediaElement.prototype.play
    let count = 0
    HTMLMediaElement.prototype.play = function () {
      const promise = play.call(this)
      if (count++ > 0) return promise
      promise.catch(() => {})
      return new Promise((resolve, reject) => {
        window.__refuse = () => reject(new DOMException('late', 'NotAllowedError'))
      })
    }
  })
  await game.press('play')
  await game.next('first started', /^started/)
  await game.press('close')
  await game.press('play')
  await game.next('second started', /^started/)
  await game.page.evaluate(() => window.__refuse())
  await sleep(200)
  check('the second video keeps its sound', !(await game.element()).muted)
  await context.close()
}

async function strict(browser) {
  console.log('== honest view: the console cannot skip the video')
  let { context, game } = await open(browser, '?strict=1')
  await game.press('play')
  const started = await game.next('strict play started', /^started/)
  await sleep(500)

  await game.page.evaluate(() => {
    window.__videos[0].currentTime = 3.9
  })
  await sleep(400)
  const element = await game.element()
  check('a seek to the end is sent back', element.time < 2.5, `time ${element.time}`)

  await game.page.evaluate(() => {
    window.__videos[0].playbackRate = 8
  })
  await sleep(100)
  check('the playback rate stays 1', (await game.element()).rate === 1)

  const ended = await game.next('ends anyway', /^ended/, 10000)
  if (started && ended) {
    const seconds = (ended.at - started.at) / 1000
    check('the end waits for the clock', seconds > 2.9, `${seconds} s`)
  }
  await context.close()

  // Without strict the same seek ends the video at once: the check above is the core, not the timing
  ;({ context, game } = await open(browser))
  await game.press('play')
  const loose = await game.next('plain play started', /^started/)
  await sleep(500)
  await game.page.evaluate(() => {
    window.__videos[0].currentTime = 3.9
  })
  const early = await game.next('without strict the seek ends it', /^ended/, 3000)
  if (loose && early) {
    const seconds = (early.at - loose.at) / 1000
    check('ended early without strict', seconds < 2, `${seconds} s`)
  }
  await context.close()
}

async function closing(browser) {
  console.log('== close while playing')
  const { context, game } = await open(browser)
  await game.press('play')
  await game.next('started', /^started/)
  await game.checkAudio('first video has sound before close')
  await game.press('close')
  await game.next('closed', /^closed$/)
  const late = await game.after(5000, /^(ended|error)/)
  check('no events after close', late.length === 0, JSON.stringify(late))
  check('the element stopped', (await game.element()).src === null)
  check('close releases audio', await game.page.evaluate(() =>
    window.__meter?.context.state === 'closed' && !window.__stream.active))
  await game.press('play')
  await game.next('plays again', /^started/)
  await game.checkAudio('second video has sound')
  await context.close()
}

async function prefetch(browser) {
  console.log('== prefetch into the browser cache')
  const url = `http://127.0.0.1:${CORS_PORT}/sample.mp4`
  const { context, game } = await open(browser, `?prefetch=${encodeURIComponent(url)}`)
  const count = requests.length
  await game.press('prefetch')
  await game.next('prefetch called', /^prefetch .* cached=false$/)
  const link = await game.page.evaluate(() => {
    const link = document.querySelector('link[rel=prefetch]')
    return link && { href: link.href, crossOrigin: link.crossOrigin, as: link.getAttribute('as') }
  })
  check('a prefetch link with CORS', link && link.href === url && link.crossOrigin === 'anonymous' && link.as === 'video',
    JSON.stringify(link))
  await sleep(1000)
  check('the video server got the request', requests.slice(count).some((r) => r.port === CORS_PORT))

  await game.press('prefetch')
  await game.next('prefetch called again', /^prefetch /)
  check('the same url is not prefetched twice', (await game.page.evaluate(() =>
    document.querySelectorAll('link[rel=prefetch]').length)) === 1)
  await context.close()

  const broken = `http://127.0.0.1:${CORS_PORT}/reset.mp4`
  const retry = await open(browser, `?prefetch=${encodeURIComponent(broken)}`)
  const hits = () => requests.filter((r) => r.url === '/reset.mp4').length
  await retry.game.press('prefetch')
  await retry.game.next('prefetch from a broken server', /^prefetch /)
  await sleep(1000)
  // The browser itself may ask twice after a reset
  const failed = hits()
  check('the server was asked', failed > 0)
  await retry.game.press('prefetch')
  await retry.game.next('prefetch after the failure', /^prefetch /)
  await sleep(1000)
  check('a failed prefetch is tried again by the next call', hits() > failed, `${hits()} requests, ${failed} before`)
  await retry.context.close()
}

const SCENARIOS = {
  plainPlay,
  crossOrigin,
  failures,
  stall,
  autoplay,
  muted,
  noCapture,
  visibility,
  gestureAfterEnd,
  replayFromOutside,
  soundOnly,
  latePromise,
  strict,
  closing,
  prefetch,
}

async function main() {
  const only = process.argv.slice(2)
  const unknown = only.filter((name) => !SCENARIOS[name])
  if (unknown.length) throw new Error('no such scenario: ' + unknown.join(', '))

  execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'lavfi', '-i', 'sine=duration=1', '-c:a', 'aac', SOUND])

  const servers = [servePage(BUNDLE.replace(/\/$/, '')), serveVideo(CORS_PORT, true), serveVideo(PLAIN_PORT, false)]
  const browser = await chromium.launch({
    executablePath: findChrome(),
    args: [
      '--use-angle=swiftshader',
      '--enable-unsafe-swiftshader',
      '--ignore-gpu-blocklist',
      '--autoplay-policy=user-gesture-required',
      '--disable-features=LocalNetworkAccessChecks',
    ],
  })

  try {
    for (const scenario of only.length ? only : Object.keys(SCENARIOS)) await SCENARIOS[scenario](browser)
  } finally {
    await browser.close()
    fs.rmSync(path.dirname(SOUND), { recursive: true, force: true })
    servers.forEach((server) => server.close())
  }

  console.log(`web: ${results.total} checks, ${results.failed} failed`)
  process.exit(results.failed ? 1 : 0)
}

main().catch((error) => {
  console.error(error)
  process.exit(1)
})
