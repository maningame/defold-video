# Changelog

## 1.2.3 — 2026-12-25

The manifest of the extension now names the SDK versions of the game. Without them Android added `READ_PHONE_STATE`,
`READ_EXTERNAL_STORAGE` and `WRITE_EXTERNAL_STORAGE` to every game with the extension; it needs none of them. A game that
removed them in its own manifest can drop that.

## 1.2.2 — 2026-12-25

A view is counted only when it was one. The Lua API is the same.

- HTML5: the first tap or key after `EVENT_ENDED` of a video that started muted played it again with sound; so did media
  keys and the media controls of the browser. After the end nothing plays it again.
- Android: the end without a rendered frame came as `EVENT_STARTED` 0x0 and `EVENT_ENDED`. Now it is `ERROR_DECODE`, a
  sound file is `ERROR_SOURCE` before it plays, and a picture that stops while the sound goes on is `ERROR_DECODE`.
- Android: after `sys.reboot` the end of the video of the old engine could count as a view of the first one in the new.
- Android: back from the background the video continues from its exact position (Android 8.0 and newer), not from the
  key frame before it, and starts only when the seek is done.
- Android: the last frame of an ended video is there again after the background (Android 7.0 and newer); the screen could
  stay black.
- An end without a frame ends the session with `ERROR_SOURCE` on every platform instead of waiting for `start_timeout`
  (for ever with 0).
- `stall_timeout` does not count the time before the first frame any more. With `strict`, a video held at its end or
  ahead of the clock ends with `ERROR_STALL`; it could be sent back for ever.
- Android `prefetch`: an error page sent as 200 and a cut file are not kept as videos, and the ones that older versions
  kept are replaced; the real files keep to `budget`; the network is checked before every file and during a download,
  and the rest goes on when a good one is back; a download nobody wants any more stops; a running one is not started
  over by the same call; 16 MiB of the device stay free.
- Android: a prefetched file that does not play is deleted, and the url plays instead. `prefetch` does not delete the
  file of the open video: back from the background it could not be opened.
- HTML5: a failed prefetch is tried again by the next call; a late refusal of `play()` does not mute the next video; the
  row order of WebGL is put back as it was.
- Tests: the Android classes and the JNI backend on the host (`test/android.sh`), the same on a device or an emulator
  (`test/device.sh`), presses of the browser test are held for frames.

## 1.2.1 — 2026-12-16

- HTML5, `[video] web_audio = 1`: without `captureStream()` or Web Audio (Safari, every browser on iOS, Firefox) the
  element plays the sound itself, as without the setting, instead of a silent video. The same when capture fails.

## 1.2.0 — 2026-12-16

- HTML5: `[video] web_audio = 1` (off by default) keeps the `<video>` muted, so Chromium browsers show no system
  media controls for it, and plays its sound through `captureStream()` and Web Audio. Without them (Safari, every
  browser on iOS, Firefox) the video plays silently. `is_muted` of `get_state` reports the sound actually heard.

## 1.1.1 — 2026-12-15

- Windows: the extension compiles again, and the editor there builds the game. On Windows the engine headers pull in
  `windows.h`, whose `ERROR_TIMEOUT` macro broke the error list of the core; the stub promised in 1.0.0 never built
  there. Only C++ names changed: the Lua API and its constants are the same.
- The e2e test builds the example for Windows too; bob 1.14.2 by default.

## 1.1.0 — 2026-12-10

- `stall_timeout` option of `play` (15 s by default, 0 off) and `ERROR_STALL`: a started video whose time stands
  still that long ends with an error. The network going away in the middle of a video left the player silent, and the
  game waited for an end that never came. Counted like the start timeout: a hidden tab or a paused app does not count.

## 1.0.0 — 2026-12-09

First release.

- `video.get_mode`, `play`, `close`, `get_state`, `prefetch`, `is_cached`; modes, events and errors as constants.
- Native core on every platform: one session at a time, events never in the frame of `play`, the start timeout,
  the honest view (`strict`), the prefetch budget, sessions of deleted scripts closed silently.
- HTML5: frames into a texture of the game; the `<video>` is not in the page; sound after the first tap when the
  browser refuses it; pause in a hidden tab; the playback rate locked to 1; prefetch into the browser cache.
- Android: a native black layer above the game with `MediaPlayer`; a failed playback is an error, never an end; the
  video continues after the background; prefetch into the cache folder, only on Wi-Fi by default.
- Windows, macOS, Linux: a stub for the editor with `[video] stub`.
- Defold 1.14.1 and newer.
