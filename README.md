<p align="center">
  <img alt="Video for Defold" src=".github/media/banner.png" width="100%">
</p>

<p align="center">
  <a href="https://github.com/maningame/defold-video/releases"><img alt="Release" src="https://img.shields.io/github/v/release/maningame/defold-video?style=flat-square&label=release&color=FFD100"></a>
  <img alt="Defold 1.14.1+" src="https://img.shields.io/badge/Defold-1.14.1%2B-111314?style=flat-square">
  <img alt="Android, HTML5" src="https://img.shields.io/badge/platform-Android%20%7C%20HTML5-111314?style=flat-square">
  <img alt="MIT" src="https://img.shields.io/badge/license-MIT-111314?style=flat-square">
</p>

<p align="center"><b>English</b> · <a href="README.ru.md">Русский</a> · <a href="https://defold.com/assets/video/">Asset Portal</a></p>

One full-screen video at a time, for short clips: a rewarded video of your own, an intro, a tutorial. On HTML5 the
frames go into a texture of the game, so the game draws over the video; on Android it plays in a native layer above
the game. An honest view mode keeps the browser console from skipping a rewarded video.

| | |
|---|---|
| Defold | 1.14.1 and newer |
| Platforms | Android, HTML5 · Windows, macOS, Linux get a stub for the editor · iOS: not yet, `play` returns false |
| Requires | nothing |

## How the video is shown

| Mode | Where | What the player sees |
|---|---|---|
| `MODE_TEXTURE` | HTML5 | frames in a texture of the game, drawn on a gui node; the game can draw over it |
| `MODE_OVERLAY` | Android | a native black layer above the game with the video fitted inside |
| `MODE_STUB` | desktops with `[video] stub = 1` | nothing; the video "plays" for `duration` seconds |
| `MODE_NONE` | iOS, desktops without the stub | `play` returns false |

The device picks the mode, not the game.

## Install

Add to `game.project` → **Project → Dependencies**, then **Project → Fetch Libraries**:

```ini
https://github.com/maningame/defold-video/archive/refs/tags/1.2.3.zip
```

## Quick start

```lua
local options = { texture = self.texture, strict = true }  -- texture: HTML5 only, see Setup
video.play("https://cdn.example.com/clip.mp4", options, function(self, event, data)
    if event == video.EVENT_STARTED then print("on screen", data.width, data.height)
    elseif event == video.EVENT_ENDED then print("watched") video.close()
    else print("failed", data.error) end
end)
```

## Setup

**The texture (HTML5).** The game creates a texture and an atlas over the whole of it, shows it on a gui node and
passes the handle to `play`. WebGL reallocates the texture to the size of the video; the node is sized by `width` and
`height` of `EVENT_STARTED`. Keep the texture until `close`.

```lua
local data = buffer.create(16, { { name = hash("rgba"), type = buffer.VALUE_TYPE_UINT8, count = 4 } })
local texture = resource.create_texture("/video.texturec",
    { type = graphics.TEXTURE_TYPE_2D, width = 4, height = 4, format = graphics.TEXTURE_FORMAT_RGBA }, data)
local atlas = resource.create_atlas("/video.texturesetc", {
    texture = "/video.texturec",
    animations = { { id = "frame", width = 4, height = 4, frame_start = 1, frame_end = 2 } },
    geometries = { { id = "frame", width = 4, height = 4, pivot_x = 0.5, pivot_y = 0.5,
        vertices = { 0, 0, 0, 4, 4, 4, 4, 0 }, uvs = { 0, 0, 0, 4, 4, 4, 4, 0 }, indices = { 0, 1, 2, 0, 2, 3 } } },
})
gui.set(msg.url(), "textures", atlas, { key = "video" })
gui.set_texture(node, "video")
gui.play_flipbook(node, "frame")
self.texture = resource.get_texture_info(texture).handle
```

**The server of the videos (HTML5)** sends `Access-Control-Allow-Origin` for requests without credentials, else
WebGL does not get the frames.

**Settings**, section `[video]` of `game.project`:

| Key | Default | Meaning |
|---|---|---|
| `stub` | 0 | `MODE_STUB` on Windows, macOS and Linux, to check the flow in the editor. Never on phones or the web |
| `cors_bypass` | 0 | HTML5: `cors=1` in the query of every url, so a copy cached by the browser without CORS is not used |
| `web_audio` | 0 | HTML5: no media controls of the browser; the sound goes through Web Audio, see "Good to know" |

**Android** needs nothing: the manifest of the extension adds `ACCESS_NETWORK_STATE` for `prefetch`.

**Videos for every platform:** MP4 (H.264 + AAC) with `moov` at the start (`ffmpeg … -movflags +faststart`). On
Android the game cannot draw over the video, so a countdown goes into the video itself, and the picture after the end
(the last frame for buttons) comes as a separate image.

## API

| Call | What it does |
|---|---|
| `video.get_mode()` | `MODE_TEXTURE`, `MODE_OVERLAY`, `MODE_STUB` or `MODE_NONE` |
| `video.play(url, options, callback)` | starts a session; false when nothing plays here, a session is open, the url is empty or the texture is missing |
| `video.close()` | ends the session, no events after it; removes the Android layer |
| `video.get_state()` | `mode`, `time`, `duration`, `width`, `height`, `is_started`, `is_ended`, `is_muted`; nil without a session |
| `video.prefetch(items, options)` | videos wanted on the device: `{{url = …, size = bytes}, …}`; `budget` (32 MiB), `unmetered_only` (true) |
| `video.is_cached(url)` | the prefetched file is on the device (Android) |

Options of `play`: `texture`, `strict` (honest view), `start_timeout` (15 s, 0 off), `stall_timeout` (15 s, 0 off),
`muted`, `duration` (the stub).

`callback(self, event, data)` runs in the script that called `play`:

| Event | When | `data` |
|---|---|---|
| `EVENT_STARTED` | the first frame is on screen | `width`, `height`, `duration` |
| `EVENT_ENDED` | watched to the end; the last frame stays until `close` | `duration` |
| `EVENT_ERROR` | cannot be shown; the session is already closed | `error`: `ERROR_TIMEOUT`, `ERROR_NETWORK`, `ERROR_DECODE`, `ERROR_SOURCE`, `ERROR_CORS`, `ERROR_AUTOPLAY`, `ERROR_TEXTURE`, `ERROR_PLAYER`, `ERROR_STALL`; `code` |

Editor hints: `video/api/video.script_api`. The whole contract: [SPEC.md](SPEC.md).

## Good to know

- **Honest view** (`strict = true`): the session keeps its own clock, at most half a second per frame. A seek or a
  faster playback rate from the browser console sends the video back, and `EVENT_ENDED` waits for the clock.
- **Stall**: a started video whose time stands still for `stall_timeout` (the network went away in the middle, the
  player says nothing) ends with `ERROR_STALL`. A hidden tab and a paused app do not count.
- **Sound in browsers**: the video starts with sound; when the browser refuses, it plays muted and the first tap
  turns the sound on. A hidden tab pauses the video.
- **Browser media controls** can appear even for a detached video. Set `[video] web_audio = 1` to keep the element
  muted and play its audio via `captureStream()` and Web Audio. Without either API the element plays the sound itself.
- **Android**: the layer is clear until the first frame, so your loading screen stays visible. It takes no touches,
  they go to the game: keep a modal screen under it. A failed playback, a sound without a picture and an end without a
  frame are never reported as watched. Back from the background the video continues where it was; before Android 8.0
  the device may go back to the key frame before it. A 404 comes as `network`, `player` or `timeout` there.
- **After the end** nothing plays the video again: a tap, a key, media keys. The next view is the next `play`.
- **Prefetch**: HTML5 loads into the browser cache (not on Save-Data or 2G); Android keeps files in the cache folder,
  only on Wi-Fi by default, and deletes the ones no longer in the list. There it keeps only whole videos, holds the real
  sizes to `budget`, waits when Wi-Fi goes away, and plays the url when the file does not play.
- `resource.create_atlas` makes Defold 1.14.1 and 1.14.2 log `ERROR:RESOURCE: Empty resource path`; the atlas
  works.

## Tests

`test/host.sh`: the core on the host, also under ASan and UBSan. `test/android.sh`: the Java classes and the JNI backend
of Android on a JVM with fakes for the classes of Android and a real HTTP server. `test/e2e.sh`: both of them plus the
example built by the build server — the web in headless Chromium with real videos from three origins (CORS, no CORS,
404, a hung server, autoplay without a gesture, a tap after the end, the console seeking a strict video), Linux under
Xvfb with the stub, a Windows build and an Android build. Needs a JDK, clang, node, `npm install`, ffmpeg and Xvfb.

`test/device.sh`: the Android side with the real `MediaPlayer` on a connected device or an emulator, in a small app
without the engine. The example itself is checked on a device by hand: it plays a bundled sample.

## License

MIT © Maningame. Made by [Maningame](https://github.com/maningame) ·
[all our Defold extensions](https://defold.com/authors/maningame/)

<sub>Android robot in the banner is reproduced from work created and shared by Google, CC BY 3.0. HTML5 logo in the banner by W3C, CC BY 3.0.</sub>
