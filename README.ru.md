<p align="center">
  <img alt="Video for Defold" src=".github/media/banner.png" width="100%">
</p>

<p align="center">
  <a href="https://github.com/maningame/defold-video/releases"><img alt="Release" src="https://img.shields.io/github/v/release/maningame/defold-video?style=flat-square&label=release&color=FFD100"></a>
  <img alt="Defold 1.14.1+" src="https://img.shields.io/badge/Defold-1.14.1%2B-111314?style=flat-square">
  <img alt="Android, HTML5" src="https://img.shields.io/badge/platform-Android%20%7C%20HTML5-111314?style=flat-square">
  <img alt="MIT" src="https://img.shields.io/badge/license-MIT-111314?style=flat-square">
</p>

<p align="center"><a href="README.md">English</a> · <b>Русский</b> · <a href="https://defold.com/assets/video/">Asset Portal</a></p>

Один ролик на весь экран за раз — для коротких роликов: свой ролик за награду, заставка, обучение. В HTML5 кадры идут в
текстуру игры, и игра рисует поверх ролика; на Android ролик играет нативный слой поверх игры. Режим честного
просмотра не даёт пропустить ролик за награду из консоли браузера.

| | |
|---|---|
| Defold | 1.14.1 и новее |
| Платформы | Android, HTML5 · Windows, macOS, Linux — заглушка для редактора · iOS: пока нет, `play` возвращает false |
| Зависимости | нет |

## Как показывается ролик

| Режим | Где | Что видит игрок |
|---|---|---|
| `MODE_TEXTURE` | HTML5 | кадры в текстуре игры на ноде gui; игра может рисовать поверх |
| `MODE_OVERLAY` | Android | нативный чёрный слой поверх игры, ролик вписан в него |
| `MODE_STUB` | ПК с `[video] stub = 1` | ничего; ролик «играет» `duration` секунд |
| `MODE_NONE` | iOS, ПК без заглушки | `play` возвращает false |

Режим выбирает устройство, а не игра.

## Установка

В `game.project` → **Project → Dependencies**, потом **Project → Fetch Libraries**:

```ini
https://github.com/maningame/defold-video/archive/refs/tags/1.2.2.zip
```

## Быстрый старт

```lua
local options = { texture = self.texture, strict = true }  -- texture: только HTML5, см. «Настройка»
video.play("https://cdn.example.com/clip.mp4", options, function(self, event, data)
    if event == video.EVENT_STARTED then print("на экране", data.width, data.height)
    elseif event == video.EVENT_ENDED then print("досмотрен") video.close()
    else print("не показан", data.error) end
end)
```

## Настройка

**Текстура (HTML5).** Игра создаёт текстуру и атлас на всю её площадь, показывает их на ноде gui и передаёт handle в
`play`. WebGL сам перевыделяет текстуру под размер ролика; размер ноды берут из `width` и `height` события
`EVENT_STARTED`. Текстуру держат до `close`.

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

**Сервер роликов (HTML5)** отдаёт `Access-Control-Allow-Origin` на запросы без кук, иначе WebGL не получит кадры.

**Настройки**, раздел `[video]` в `game.project`:

| Ключ | По умолчанию | Что значит |
|---|---|---|
| `stub` | 0 | `MODE_STUB` на Windows, macOS и Linux — проверить сценарий в редакторе. На телефонах и в вебе никогда |
| `cors_bypass` | 0 | HTML5: `cors=1` в query каждой ссылки, чтобы не взять копию из кэша браузера без CORS |
| `web_audio` | 0 | HTML5: без системного плеера браузера, звук идёт через Web Audio, см. «Полезно знать» |

**Android** ничего не требует: манифест расширения добавляет `ACCESS_NETWORK_STATE` для `prefetch`.

**Ролики для всех платформ:** MP4 (H.264 + AAC) с `moov` в начале (`ffmpeg … -movflags +faststart`). На Android игра
не может рисовать поверх ролика, поэтому отсчёт вшивают в сам ролик, а картинку после конца (последний кадр под
кнопки) отдают отдельным изображением.

## API

| Вызов | Что делает |
|---|---|
| `video.get_mode()` | `MODE_TEXTURE`, `MODE_OVERLAY`, `MODE_STUB` или `MODE_NONE` |
| `video.play(url, options, callback)` | начинает показ; false, если здесь ничего не играет, показ уже открыт, ссылка пустая или нет текстуры |
| `video.close()` | заканчивает показ, событий после него нет; снимает слой Android |
| `video.get_state()` | `mode`, `time`, `duration`, `width`, `height`, `is_started`, `is_ended`, `is_muted`; nil без показа |
| `video.prefetch(items, options)` | какие ролики нужны на устройстве: `{{url = …, size = байты}, …}`; `budget` (32 МиБ), `unmetered_only` (true) |
| `video.is_cached(url)` | скачанный файл этой ссылки лежит на устройстве (Android) |

Опции `play`: `texture`, `strict` (честный просмотр), `start_timeout` (15 с, 0 — выключен), `stall_timeout` (15 с,
0 — выключен), `muted`, `duration` (заглушка).

`callback(self, event, data)` вызывается в скрипте, который позвал `play`:

| Событие | Когда | `data` |
|---|---|---|
| `EVENT_STARTED` | первый кадр на экране | `width`, `height`, `duration` |
| `EVENT_ENDED` | досмотрен до конца; последний кадр остаётся до `close` | `duration` |
| `EVENT_ERROR` | показать нельзя; показ уже закрыт | `error`: `ERROR_TIMEOUT`, `ERROR_NETWORK`, `ERROR_DECODE`, `ERROR_SOURCE`, `ERROR_CORS`, `ERROR_AUTOPLAY`, `ERROR_TEXTURE`, `ERROR_PLAYER`, `ERROR_STALL`; `code` |

Подсказки редактора: `video/api/video.script_api`. Весь контракт: [SPEC.md](SPEC.md).

## Полезно знать

- **Честный просмотр** (`strict = true`): у показа свои часы, не больше полсекунды за кадр. Перемотку и ускорение из
  консоли браузера показ откатывает, а `EVENT_ENDED` ждёт часы.
- **Ролик встал**: если время начавшегося ролика `stall_timeout` секунд стоит на месте (сеть пропала посреди ролика,
  а плеер молчит), показ кончается ошибкой `ERROR_STALL`. Свёрнутая вкладка и приложение в фоне не считаются.
- **Звук в браузерах**: ролик стартует со звуком; если браузер не пускает, ролик идёт без звука, и первый тап его
  включает. Свёрнутая вкладка ставит ролик на паузу.
- **Системный плеер** может появиться даже у видео вне страницы. С настройкой `[video] web_audio = 1` звук
  элемента выключен, его дорожку играет Web Audio через `captureStream()`. Без поддержки этих API звук играет сам элемент.
- **Android**: до первого кадра слой прозрачный, и экран загрузки игры виден. Касания слой не берёт, они идут в
  игру — держите под ним модальный экран. Неудачный показ, звук без
  картинки и конец без единого кадра никогда не приходят как досмотренные. После возврата из фона ролик продолжается с
  того же места, до Android 8.0 устройство может вернуться к ключевому кадру перед ним. 404 там приходит как `network`, `player` или `timeout`.
- **После конца** ничто не запускает ролик снова: ни тап, ни клавиша, ни медиаклавиши. Следующий показ — это следующий
  `play`.
- **Прогрев**: HTML5 грузит в кэш браузера (не в режиме экономии и не на 2G); Android держит файлы в папке кэша,
  по умолчанию качает только по Wi-Fi и удаляет те, которых больше нет в списке. Там он хранит только целые ролики,
  держит настоящие размеры в пределах `budget`, ждёт, если Wi-Fi пропал, и играет саму ссылку, если файл не играется.
- `resource.create_atlas` в Defold 1.14.1 и 1.14.2 пишет в лог `ERROR:RESOURCE: Empty resource path`; атлас при
  этом работает.

## Тесты

`test/host.sh` — ядро на ПК, ещё и под ASan и UBSan. `test/android.sh` — классы Java и JNI-часть Android на JVM:
классы самого Android поддельные, HTTP-сервер настоящий. `test/e2e.sh` — оба плюс пример, собранный сборщиком: веб в
headless Chromium с настоящими роликами с трёх адресов (CORS, без CORS, 404, зависший сервер, старт без жеста, тап
после конца, перемотка честного ролика из консоли), Linux под Xvfb с заглушкой, сборки Windows и Android. Нужны JDK,
clang, node, `npm install`, ffmpeg и Xvfb.

`test/device.sh` — Android с настоящим `MediaPlayer` на подключённом устройстве или эмуляторе, в маленьком приложении без
движка. Сам пример проверяется на устройстве руками: он играет вшитый образец.

## Лицензия

MIT © Maningame. Сделано [Maningame](https://github.com/maningame) ·
[все наши расширения Defold](https://defold.com/authors/maningame/)

<sub>Робот Android на шапке воспроизведён по работе Google, CC BY 3.0. Логотип HTML5 на шапке — W3C, CC BY 3.0.</sub>
