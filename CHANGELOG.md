# Changelog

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
