#!/usr/bin/env node
// Scenarios on a device, run by test/device.sh. Videos come from a server here through `adb reverse`. The test videos
// have four colors of the same length and one key frame at the start: the color on the screen tells the position.

const fs = require('fs')
const path = require('path')
const http = require('http')
const { promisify } = require('util')
const { execFile, execFileSync, spawn } = require('child_process')

const SERIAL = process.env.SERIAL
const OUT = process.env.OUT
const PORT = parseInt(process.env.PORT || '8850', 10)
const APP = 'com.maningame.video.test'
const COLORS = { red: [255, 0, 0], green: [0, 128, 0], blue: [0, 0, 255], white: [255, 255, 255] }
// An emulator without hardware acceleration is slow
const WAIT = parseInt(process.env.WAIT || '60000', 10)

// Not the sync ones: the server of the videos lives in this process and must answer meanwhile
const run = promisify(execFile)
const adb = async (...args) => (await run('adb', ['-s', SERIAL, ...args], { maxBuffer: 1 << 28, encoding: 'buffer' })).stdout
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const url = (name) => `http://127.0.0.1:${PORT}/${name}`
const results = { total: 0, failed: 0 }
const asked = []
const answers = {}
const lines = []
let SDK = 0
let cursor = 0

function check(title, ok, detail) {
  results.total++
  if (!ok) results.failed++
  console.log(`${ok ? '  ok  ' : 'FAIL  '} ${title}${ok || detail === undefined ? '' : ' — ' + detail}`)
}

function ffmpeg(name, ...args) {
  execFileSync('ffmpeg', ['-v', 'error', '-y', ...args, path.join(OUT, name)])
  return fs.readFileSync(path.join(OUT, name))
}

function makeVideos() {
  // Without sc_threshold 0 every change of the color would be a key frame
  const h264 = ['-c:v', 'libx264', '-profile:v', 'baseline', '-pix_fmt', 'yuv420p', '-g', '1000', '-sc_threshold', '0', '-movflags', '+faststart']
  const color = (seconds) => (name) => ['-f', 'lavfi', '-i', `color=${name}:s=320x180:r=10:d=${seconds}`]
  const sound = (seconds) => ['-f', 'lavfi', '-i', `sine=duration=${seconds}`]
  const colors = (seconds) => [...Object.keys(COLORS).flatMap(color(seconds)), ...sound(4 * seconds)]
  const concat = ['-filter_complex', '[0][1][2][3]concat=n=4:v=1[v]', '-map', '[v]', '-map', '4', '-c:a', 'aac']
  const video = ffmpeg('colors.mp4', ...colors(1), ...concat, ...h264)
  answers['long.mp4'] = ffmpeg('long.mp4', ...colors(8), ...concat, ...h264)
  answers['colors.mp4'] = video
  answers['short.mp4'] = ffmpeg('short.mp4', '-f', 'lavfi', '-i', 'color=red:s=320x180:r=10:d=0.2', ...h264)
  answers['silent.mp4'] = ffmpeg('silent.mp4', '-i', path.join(OUT, 'colors.mp4'), '-an', '-c', 'copy')
  answers['sound.mp4'] = ffmpeg('sound.mp4', ...sound(2), '-c:a', 'aac')
  answers['page.mp4'] = Buffer.from('<!DOCTYPE html><html><body>error</body></html>')

  // Good boxes with a codec that no device has. Garbage in the stream itself is no test: some decoders draw it
  const broken = Buffer.from(video)
  broken.write('zzzz', broken.indexOf('avc1', broken.indexOf('stsd')), 'latin1')
  answers['broken.mp4'] = broken
}

function serve() {
  return http.createServer((req, res) => {
    const name = req.url.slice(1)
    const body = answers[name]
    asked.push(name)
    if (process.env.VERBOSE) console.log(`  server: ${name} ${req.headers.range || ''}`)
    if (!body) return res.writeHead(404).end()
    const range = /bytes=(\d+)-(\d*)/.exec(req.headers.range || '')
    if (!range) return res.writeHead(200, { 'Content-Length': body.length, 'Accept-Ranges': 'bytes' }).end(body)
    const start = parseInt(range[1], 10)
    const end = range[2] ? Math.min(parseInt(range[2], 10), body.length - 1) : body.length - 1
    res.writeHead(206, { 'Content-Length': end - start + 1, 'Content-Range': `bytes ${start}-${end}/${body.length}` })
    res.end(body.subarray(start, end + 1))
  }).listen(PORT, '127.0.0.1')
}

async function send(command) {
  // `|` is for the shell of the device too
  await adb('shell', `am start -n ${APP}/.MainActivity${command ? ` --es cmd '${command}'` : ''} > /dev/null 2>&1`)
}

async function next(title, pattern, timeout = WAIT) {
  const start = Date.now()
  while (Date.now() - start < timeout) {
    for (; cursor < lines.length; cursor++) {
      const line = lines[cursor]
      if (pattern.test(line)) {
        cursor++
        if (title) check(title, true)
        return line
      }
      if (/^(started|ended|error)/.test(line)) {
        check(title || String(pattern), false, `got "${line}"`)
        cursor++
        return null
      }
    }
    await sleep(50)
  }
  check(title || String(pattern), false, 'not seen: ' + JSON.stringify(lines.slice(-4)))
  return null
}

async function ask(command, pattern) {
  await send(command)
  return next('', pattern)
}

// The app writes the position a few times a second: a command to an emulator takes longer than a second
function time() {
  const last = lines.filter((line) => line.startsWith('time ')).pop()
  return last ? parseFloat(last.split(' ')[1]) : 0
}

async function waitTime(seconds) {
  for (const start = Date.now(); time() < seconds && Date.now() - start < WAIT; ) await sleep(50)
}

const cached = async (name) => (await ask(`cached|${url(name)}`, /^cached/)) === 'cached true'

async function play(name, start = 60, stall = 60) {
  await ask(`play|${url(name)}|${start}|${stall}`, /^play true/)
}

async function close() {
  await ask('close', /^done close/)
}

// Name of the nearest color in the middle of the screen, magenta is the game under the video
async function screen() {
  const raw = await adb('exec-out', 'screencap')
  const width = raw.readUInt32LE(0)
  const height = raw.readUInt32LE(4)
  const at = raw.length - width * height * 4 + ((height >> 1) * width + (width >> 1)) * 4
  const all = Object.assign({ magenta: [255, 0, 255], black: [0, 0, 0] }, COLORS)
  const far = (color) => color.reduce((sum, value, i) => sum + Math.abs(value - raw[at + i]), 0)
  return Object.keys(all).sort((a, b) => far(all[a]) - far(all[b]))[0]
}

async function waitScreen(color, timeout = WAIT) {
  const start = Date.now()
  let last = ''
  while (Date.now() - start < timeout) {
    last = await screen()
    if (last === color) return last
    await sleep(200)
  }
  return last
}

async function home() {
  await adb('shell', 'input', 'keyevent', 'KEYCODE_HOME')
}

// ---------------------------------------------------------------------------------------------------------------

const SCENARIOS = {
  async whole() {
    for (const name of ['colors.mp4', 'silent.mp4']) {
      await play(name)
      await next(`${name}: started with its size`, /^started 320x180$/)
      await next(`${name}: ended`, /^ended$/)
      check(`${name}: the last frame stays`, await screen() === 'white', await screen())
      await close()
      const under = await waitScreen('magenta', 10000)
      check(`${name}: the layer is gone`, under === 'magenta', under)
    }
  },

  async short() {
    await play('short.mp4')
    await next('two frames are a start', /^started 320x180$/)
    await next('and an end', /^ended$/)
    await close()
  },

  async noPicture() {
    await play('sound.mp4')
    await next('a sound file is not a video', /^error source$/)
    await play('broken.mp4')
    await next('an unknown codec is an error', /^error /)
    await play('page.mp4')
    await next('a page is an error', /^error /)
    await play('missing.mp4')
    await next('404 is an error', /^error /)
  },

  async background() {
    await play('long.mp4')
    await next('started', /^started/)
    await waitTime(16.2)
    await home()
    await sleep(3000)
    const count = lines.length
    await send()
    const seen = []
    while (!lines.slice(cursor).some((line) => /^(ended|error)/.test(line))) {
      const color = await screen()
      if (color !== seen[seen.length - 1]) seen.push(color)
    }
    await next('ends once after the return', /^ended$/, 2 * WAIT)
    const at = Math.min(...lines.slice(count).filter((line) => line.startsWith('time ')).map((line) => parseFloat(line.slice(5))))

    if (SDK >= 26) {
      check('goes on from the position', at >= 16.2, at)
      check('no frame from before it', !seen.includes('red') && !seen.includes('green'), seen.join())
    } else {
      console.log(`  info before Android 8.0 the device decides: from ${at}, ${seen.join()}`)
    }
    await close()
  },

  async backgroundAfterEnd() {
    await play('colors.mp4')
    await next('started', /^started/)
    await next('ended', /^ended$/)

    for (let i = 1; i <= 3; i++) {
      await home()
      await sleep(3000)
      const away = await screen()
      await send()
      const last = await waitScreen('white', 20000)
      if (SDK >= 24) check(`return ${i}: the last frame is back`, last === 'white', `${last}, away ${away}`)
      else console.log(`  info before Android 7.0, return ${i}: ${last}`)
    }

    check('no events after the end', !lines.slice(cursor).some((line) => /^(started|ended|error)/.test(line)))
    await close()
  },

  async backgroundEarly() {
    await play('colors.mp4')
    await home()
    await sleep(2000)
    await send()
    await sleep(300)
    await home()
    await sleep(2000)
    await send()
    await next('started after going away while preparing', /^started/)
    await next('ended', /^ended$/)
    await close()
  },

  async cache() {
    await send(`prefetch|33554432|any|${url('page.mp4')},${url('colors.mp4')}`)
    const start = Date.now()
    while (!(await cached('colors.mp4')) && Date.now() - start < WAIT) await sleep(200)
    check('a video is cached', await cached('colors.mp4'))
    check('a page is not', !(await cached('page.mp4')))
    const count = asked.length
    await play('colors.mp4')
    await next('started from the file', /^started/)
    await next('ended', /^ended$/)
    await close()
    check('the server was not asked', asked.length === count, asked.slice(count).join())

    // The boxes are good, the frames are not: the file goes away and the url plays
    answers['fixed.mp4'] = answers['broken.mp4']
    await send(`prefetch|33554432|any|${url('fixed.mp4')}`)
    while (!(await cached('fixed.mp4')) && Date.now() - start < 2 * WAIT) await sleep(200)
    answers['fixed.mp4'] = answers['colors.mp4']
    await play('fixed.mp4')
    await next('the url plays instead of the broken file', /^started/)
    await next('ended', /^ended$/)
    await close()
    check('the broken file is deleted', !(await cached('fixed.mp4')))
  },

  // The server is behind adb and answers without any network: only the answer of the extension changes
  async network() {
    if (!SERIAL.startsWith('emulator-')) return console.log('  skipped: only on an emulator, it turns the network off')

    const svc = (state) => adb('shell', `svc wifi ${state}; svc data ${state}`)
    const count = () => asked.filter((name) => name === 'wait.mp4').length
    const until = async (condition) => {
      for (const start = Date.now(); !condition() && Date.now() - start < 3 * WAIT; ) await sleep(200)
      return condition()
    }

    answers['wait.mp4'] = answers['colors.mp4']
    await svc('disable')
    await sleep(5000)
    await send(`prefetch|33554432|any|${url('wait.mp4')}`)
    await next('', /^done prefetch/)
    await sleep(3000)
    check('no network: nothing is asked', count() === 0, count())
    await svc('enable')
    check('the download starts by itself with the network', await until(() => count() > 0))
    await sleep(2000)
    check('the video is cached', await cached('wait.mp4'))
  },

  async reboot() {
    await play('long.mp4')
    await next('started', /^started/)
    await send('reboot')
    await play('silent.mp4')
    await next('the video after a reboot starts', /^started/)
    await next('and ends', /^ended$/)
    await close()
  },
}

async function main() {
  const names = process.argv.slice(2)
  SDK = parseInt(await adb('shell', 'getprop', 'ro.build.version.sdk'), 10)
  makeVideos()
  const server = serve()
  await adb('reverse', `tcp:${PORT}`, `tcp:${PORT}`)
  await adb('logcat', '-c')
  const log = spawn('adb', ['-s', SERIAL, 'logcat', '-v', 'raw', '-s', 'videotest:I'])
  let tail = ''
  log.stdout.on('data', (data) => {
    const parts = (tail + data).split(/\r?\n/)
    tail = parts.pop()
    lines.push(...parts.filter((line) => !line.startsWith('-----')))
  })
  await adb('shell', 'am', 'force-stop', APP)
  await send()
  await next('the app started', /^created true$/)

  for (const name of names.length ? names : Object.keys(SCENARIOS)) {
    console.log('== ' + name)
    await SCENARIOS[name]()
  }

  await adb('shell', 'am', 'force-stop', APP)
  log.kill()
  server.close()
  console.log(`device ${SERIAL}, API ${SDK}: ${results.total} checks, ${results.failed} failed`)
  process.exit(results.failed ? 1 : 0)
}

main().catch((error) => {
  console.error(error)
  process.exit(1)
})
