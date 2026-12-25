# Video: behaviour and contract

This is the contract for the native core (`video/src/core.cpp`), the Lua API (`video/src/video.cpp`) and the
platform backends (`platform_*.cpp`, `lib/web/library_video.js`, `src/java/com/maningame/video/*.java`). All of them
follow it, the tests check it.

## Idea

One video at a time, full screen, for short clips: a rewarded video of the game's own, an intro, a tutorial. The
extension plays the video and reports how it went. Everything around it is the game's: what to play, the buttons
after the video, texts, rewards, analytics.

The device chooses how the video is shown, not the game:

| Mode | Where | What the player sees |
|---|---|---|
| `MODE_TEXTURE` | HTML5 | frames go into a texture of the game; the game draws it on a gui node and can draw over it |
| `MODE_OVERLAY` | Android | a native layer above the game with the video fitted inside on black; the game is hidden under it from the first frame |
| `MODE_STUB` | Windows, macOS, Linux with `[video] stub = 1` | nothing: the video "plays" for `duration` seconds, so the flow can be checked in the editor |
| `MODE_NONE` | iOS, desktop without the stub | nothing plays, `play` returns false |

## Lua API

Global module `video`, registered by the extension.

```lua
video.get_mode()                         -- MODE_*
video.play(url, options, callback)       -- true when the session started
video.close()                            -- ends the session, no events after it
video.get_state()                        -- table, nil without a session
video.prefetch(items, options)           -- items: {{url = string, size = bytes}, ...}
video.is_cached(url)                     -- the file is on the device (Android)
```

### play

`play` starts a session and returns true. It returns false and does nothing when the mode is `MODE_NONE`, a session
is already open, the url is empty, or `MODE_TEXTURE` got no `texture`.

| Option | Type | Default | Meaning |
|---|---|---|---|
| `texture` | number | — | `MODE_TEXTURE` only, required: `resource.get_texture_info(path).handle` of a texture the game keeps alive until `close` |
| `strict` | boolean | false | honest view, see below |
| `start_timeout` | number | 15 | seconds to the first frame; then `EVENT_ERROR` with `timeout`. 0 turns it off |
| `stall_timeout` | number | 15 | seconds the time of a started video may stand still; then `EVENT_ERROR` with `stall`. 0 turns it off |
| `muted` | boolean | false | start without sound |
| `duration` | number | 4 | `MODE_STUB` only: how long the stub plays |

### Events

`callback(self, event, data)` runs in the context of the script that called `play`, from the engine update of a
later frame. When that script is deleted, the session closes without events.

| Event | When | `data` |
|---|---|---|
| `EVENT_STARTED` | the first frame is on screen | `width`, `height` (0 in the stub), `duration` (0 when unknown) |
| `EVENT_ENDED` | the video was watched to the end | `duration` |
| `EVENT_ERROR` | the video cannot be shown; the session is already closed | `error`, `code` |

A session gives one `EVENT_ENDED` or one `EVENT_ERROR`, never both. An end without a single frame (a sound file, a
picture the device cannot decode) is an error, not a view.

After `EVENT_ENDED` the session stays open: the texture keeps the last frame, the overlay keeps showing it, and nothing
(a tap, a key, media keys, the tab shown again) plays the video once more. `get_state` keeps what it had then. The game
draws what comes next (with the overlay it cannot draw over the video, so it prepares its own picture, for example
a poster image) and calls `close`. `close` may be called from the callback.

Errors:

| `error` | Meaning |
|---|---|
| `timeout` | no first frame within `start_timeout` |
| `network` | the network failed while loading |
| `decode` | the file is broken or the codec is not supported |
| `source` | the url gives no video: 404, not a video, a sound without a picture, unsupported source. Browsers report a refused CORS request this way too |
| `cors` | the browser refused to give the frames to WebGL: the server sent no `Access-Control-Allow-Origin` |
| `autoplay` | the browser refused to start the video even without sound |
| `texture` | the frame could not be copied into the texture |
| `player` | any other failure of the platform player |
| `stall` | the video started, then its time stood still for `stall_timeout`: the network went away in the middle and the player reports nothing |

`code` is the platform code when there is one (`MediaError.code` in browsers; on Android `extra` of the
`MediaPlayer` error, or `what` when `extra` is 0), else 0. Android does not tell a 404 or an error page from other
failures: they come as `network`, `decode` or `player`, and as `timeout` when `MediaPlayer` keeps trying longer than
`start_timeout`.

### State

`get_state()` returns nil without a session, else:

| Key | Meaning |
|---|---|
| `mode` | `MODE_*` |
| `time` | position in seconds |
| `duration` | 0 when unknown |
| `width`, `height` | size of the video, 0 until known |
| `is_started`, `is_ended` | `EVENT_STARTED` / `EVENT_ENDED` was sent |
| `is_muted` | the video plays without sound (`muted`, or the browser refused sound until a tap) |

### Stall timeout

A started video whose time does not move counts the stall like the start timeout counts the wait: by engine frames, at
most 0.5 s per frame, so a hidden tab or a paused app does not count. The count begins with the frame after
`EVENT_STARTED`. Any change of the time starts it again, except a jump that the honest view sends back and the way back
itself: a video held ahead of the clock, or at its end, does not play and ends with `stall`. After `EVENT_ENDED` the video stands on its last frame, and nothing is counted.

### Honest view

With `strict = true` the session keeps its own clock. It runs with real time, at most 0.5 s per engine frame, so a
hidden tab or a paused app does not count. The video may be ahead of the clock by at most 1 s; when it is further
(seek or a faster `playbackRate` from the browser console), it is sent back to the clock. `EVENT_ENDED` comes only
when the clock is within 1 s of the end; an end reached earlier sends the video back too.

It matters on the web, where the page is open to the player. The Android player has no way to seek, so `strict`
changes nothing there; neither in the stub. The playback rate is locked to 1 in browsers in any case.

### prefetch

`prefetch(items, options)` says which videos the game wants on the device, in order of importance. Items without
`size` are skipped: the budget cannot count them. An item that does not fit in what is left of the budget is skipped,
the next smaller ones may still fit.

| Option | Type | Default | Meaning |
|---|---|---|---|
| `budget` | number | 33554432 (32 MiB) | bytes for all items. Android holds the real files to it too, whatever `size` says |
| `unmetered_only` | boolean | true | Android: download only on an unmetered network (Wi-Fi) |

- **HTML5**: `<link rel=prefetch as=video crossorigin=anonymous>` into the browser cache, once per url per page.
  A url that failed is tried again by the next call. Nothing is loaded with Save-Data or on 2G. The cache is the
  browser's, `is_cached` is always false.
- **Android**: files in `<cacheDir>/defold-video/`, one per url, downloaded one at a time into a `.part` file and
  renamed when complete. Every call deletes the files that are not in the list, on any network, except the file of the
  open video: that one goes with `close`. `play` of a url with a complete file plays the file.
  - Only MP4, 3GP, MOV, WebM and MKV are kept, told by their first bytes and not by `Content-Type`; MP4 must have its
    whole index and media. An error page sent as 200 is dropped at its first bytes. The size must be `Content-Length`
    when the server sends one.
  - A download stops when it gets over what is left of the budget or leaves less than 16 MiB of free space.
  - The network is checked before every file and once a second during a download. Without a network that may be used the
    rest waits for one (Android 7.0 and newer, at most 10 times per call; older ones wait for the next call).
  - A new call replaces the last one. A running download goes on when its url is in the new list too, else it stops.
  - A file that does not play is deleted. When nothing was shown yet, the url itself plays instead, once and within the
    same `start_timeout`. A url that gave such a file twice is not downloaded again until the app restarts.
- **Stub, none**: nothing.

## Web

- One `<video>` for the whole game, never added to the page. `crossOrigin = "anonymous"`, `playsinline`,
  no picture-in-picture, no remote playback.
- On every engine update a new frame (by `requestVideoFrameCallback`, else by a change of `currentTime`) is copied
  into the texture with `texImage2D` / `texSubImage2D`, rows flipped. WebGL reallocates the texture to the size of
  the video; the engine keeps its own size, so the gui node must use the whole texture (UV 0..1) and be sized by
  `width` / `height` of `EVENT_STARTED`. The texture binding and the row order are restored after the copy.
- After the end the last frame is copied once more and the element is emptied, so the browser has nothing to replay.
- Sound: the video starts with sound. When the browser refuses, it plays muted and the first tap, click or key in
  the page turns the sound on. Safari lets an element play sound when it was loaded inside a gesture, so the first
  tap in the game before any video loads the empty element.
- With `[video] web_audio = 1` the element stays muted even after a gesture, so Chromium does not open system
  media controls. Its audio track goes through `captureStream()` to Web Audio. No second download or playback clock.
  Without capture or Web Audio (Safari, every browser on iOS, Firefox) the element plays the sound itself, as without
  the setting. `is_muted` reports the audio output, and `muted = true` skips capture. Closing a session disconnects its source, stops its tracks and closes its audio context.
- A hidden tab pauses the video, a visible one resumes it. A pause that the game did not ask for (media keys,
  headset) is undone.
- The server of the video must send `Access-Control-Allow-Origin` for requests without credentials.
- `[video] cors_bypass = 1` adds `cors=1` to the query of every url (play and prefetch). The browser cache does not
  tell a CORS response from a plain one: a video once loaded without CORS (by older code of the page) comes from the
  cache without the header, and the video fails. Another url skips that cache entry.

## Android

- A window above the game (`WindowManager`) with a `SurfaceView` fitted inside by the aspect of the video. The window
  is clear until the first frame, so the loading screen of the game stays visible; from the first frame it is black.
  It does not take touches: they go to the game, so the game keeps a modal screen under it.
- The player is `MediaPlayer`. `EVENT_STARTED` comes with the first rendered frame (`MEDIA_INFO_VIDEO_RENDERING_START`),
  `EVENT_ENDED` with completion after it, `EVENT_ERROR` with any error: a failed playback is never reported as completed.
  Completion without a rendered frame and a picture that stops while the sound goes on (`MEDIA_INFO_VIDEO_NOT_PLAYING`)
  are `decode`; a source without a video track is `source` before it plays.
  A source that cannot be set (missing file, bad url) is `source`; `MEDIA_ERROR_IO` and timeouts are `network`;
  `MEDIA_ERROR_MALFORMED` and `MEDIA_ERROR_UNSUPPORTED` are `decode`; the rest is `player`.
- The app goes to the background: the surface is destroyed and the position remembered; back in the foreground the
  video continues from there. Android 8.0 and newer are asked for the exact position. Older ones have no such request:
  where they go on is up to the device, at worst from the key frame before the position. After the end a copy of the
  last frame is shown (Android 7.0 and newer; on older ones the player is asked for a frame near the end).
- The layer is removed by `close`, by `EVENT_ERROR`, and when the engine shuts down.
- Permission `ACCESS_NETWORK_STATE` comes with the extension manifest (for `unmetered_only`).

## Settings

`game.project`, section `[video]`:

| Key | Default | Meaning |
|---|---|---|
| `stub` | 0 | `MODE_STUB` on Windows, macOS and Linux. Never on phones or the web |
| `cors_bypass` | 0 | web: `cors=1` in the query of every url |
| `web_audio` | 0 | web: the element stays muted, its sound goes through Web Audio, see "Web" |

## Content

What a video for all platforms needs:

- MP4 (H.264 + AAC), `moov` at the start (`-movflags +faststart`): every browser and Android play it, and it starts
  before it is fully loaded.
- With the overlay the game cannot draw over the video: a countdown or other hints go into the video itself, and the
  picture after the end (the last frame for buttons) comes as a separate image.
- `Access-Control-Allow-Origin` on the server for the web.
- The size in bytes known in advance, for `prefetch`.
- A key frame every second or two (`-g 60`): back from the background Android has less to decode up to the position.

## Not in 1.0

iOS; frames into a texture on phones; streaming (HLS, DASH); several videos at once; seek and pause from the game;
controls drawn by the extension.
