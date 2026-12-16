// Web backend (SPEC.md, "Web"): the video plays in a <video> that is never added to the page, WebGL copies its frames
// into the texture of the game. One element for the whole game: one video at a time.
const LibraryDefoldVideo = {
  $DefoldVideo__deps: ['$GL'],
  $DefoldVideo: {
    // Codes match WebError in platform_web.cpp
    ERROR: {
      NONE: 0,
      NETWORK: 1,
      DECODE: 2,
      SOURCE: 3,
      CORS: 4,
      AUTOPLAY: 5,
      TEXTURE: 6,
      PLAYER: 7,
    },

    // readyState from which the element has a frame
    HAVE_CURRENT_DATA: 2,

    video: null,
    url: '',
    cors_bypass: false,
    wants_sound: true,
    web_audio: false,
    audio_context: null,
    audio_source: null,
    error: 0,
    code: 0,
    has_frame: false,
    is_unlocked: false,
    // requestVideoFrameCallback marked a new frame. Until it fires once, a new frame is told by a change of time
    is_frame_dirty: false,
    frame_count: 0,
    last_time: -1,
    // The texture memory was allocated for this size: frames of the same size go into it
    allocated: null,
    prefetched: {},

    // The browser cache does not tell a CORS response from a plain one: a video once loaded without CORS comes from
    // the cache without the header and fails. Another url skips that entry ([video] cors_bypass)
    source_url: function (url) {
      if (!DefoldVideo.cors_bypass) {
        return url;
      }

      const hash = url.indexOf('#');
      const base = hash < 0 ? url : url.substring(0, hash);
      const tail = hash < 0 ? '' : url.substring(hash);

      return base + (base.indexOf('?') < 0 ? '?' : '&') + 'cors=1' + tail;
    },

    reset: function () {
      DefoldVideo.error = DefoldVideo.ERROR.NONE;
      DefoldVideo.code = 0;
      DefoldVideo.has_frame = false;
      DefoldVideo.is_frame_dirty = false;
      DefoldVideo.frame_count = 0;
      DefoldVideo.last_time = -1;
      DefoldVideo.allocated = null;
    },

    fail: function (error, code) {
      if (!DefoldVideo.url || DefoldVideo.error) {
        return;
      }

      DefoldVideo.error = error;
      DefoldVideo.code = code || 0;
    },

    element: function () {
      if (DefoldVideo.video) {
        return DefoldVideo.video;
      }

      const video = document.createElement('video');

      // Without CORS the browser does not give frames of another origin to WebGL
      video.crossOrigin = 'anonymous';
      video.preload = 'auto';
      video.playsInline = true;
      video.setAttribute('playsinline', '');
      video.setAttribute('webkit-playsinline', '');
      video.disablePictureInPicture = true;
      video.disableRemotePlayback = true;
      video.loop = false;

      video.addEventListener('error', function () {
        const media_error = video.error;
        const code = media_error ? media_error.code : 0;
        const errors = DefoldVideo.ERROR;
        // MediaError: 1 aborted, 2 network, 3 decode, 4 source not supported (a refused CORS request looks the same)
        const error = code === 2 ? errors.NETWORK : code === 3 ? errors.DECODE : code === 4 ? errors.SOURCE : errors.PLAYER;

        DefoldVideo.fail(error, code);
      });

      video.addEventListener('ratechange', function () {
        if (video.playbackRate !== 1) {
          video.playbackRate = 1;
        }

        if (video.defaultPlaybackRate !== 1) {
          video.defaultPlaybackRate = 1;
        }
      });

      video.addEventListener('pause', DefoldVideo.on_pause);
      video.addEventListener('playing', DefoldVideo.connect_audio);

      if (video.requestVideoFrameCallback) {
        const on_frame = function () {
          DefoldVideo.is_frame_dirty = true;
          DefoldVideo.frame_count++;
          video.requestVideoFrameCallback(on_frame);
        };

        video.requestVideoFrameCallback(on_frame);
      }

      document.addEventListener('visibilitychange', DefoldVideo.on_visibility);

      ['pointerdown', 'touchend', 'mousedown', 'keydown'].forEach(function (type) {
        window.addEventListener(type, DefoldVideo.on_gesture, true);
      });

      DefoldVideo.video = video;

      return video;
    },

    connect_audio: function () {
      const context = DefoldVideo.audio_context;
      const video = DefoldVideo.video;

      if (!context || DefoldVideo.audio_source || video.paused) {
        return;
      }

      try {
        const stream = video.captureStream();
        stream.getVideoTracks().forEach(function (track) { track.stop(); });

        if (stream.getAudioTracks().length) {
          DefoldVideo.audio_source = context.createMediaStreamSource(stream);
          DefoldVideo.audio_source.connect(context.destination);
        }
      } catch (error) {
        DefoldVideo.close_audio();
        video.muted = false;
        DefoldVideo.play();
      }
    },

    // Sound of the muted element through Web Audio ([video] web_audio). Null where the browser cannot capture it:
    // there the element plays the sound itself
    create_audio: function (video) {
      if (!video.captureStream || !window.AudioContext) {
        return null;
      }

      try {
        return new AudioContext();
      } catch (error) {
        return null;
      }
    },

    close_audio: function () {
      const source = DefoldVideo.audio_source;

      if (source) {
        source.disconnect();
        source.mediaStream.getTracks().forEach(function (track) { track.stop(); });
        DefoldVideo.audio_source = null;
      }

      if (DefoldVideo.audio_context) {
        DefoldVideo.audio_context.close().catch(function () {});
        DefoldVideo.audio_context = null;
      }
    },

    is_muted: function () {
      const context = DefoldVideo.audio_context;

      if (context) {
        return !DefoldVideo.audio_source || context.state !== 'running';
      }

      return DefoldVideo.video.muted;
    },

    // The browser allows sound after a gesture of the player, and the video starts later. Safari lets an element play
    // sound when it was loaded inside a gesture: the first tap in the game loads the empty element. A video that
    // started muted gets its sound with the next gesture
    on_gesture: function () {
      const video = DefoldVideo.video;

      if (!video) {
        return;
      }

      if (!DefoldVideo.url) {
        if (!DefoldVideo.is_unlocked) {
          DefoldVideo.is_unlocked = true;
          video.load();
        }

        return;
      }

      const context = DefoldVideo.audio_context;

      if (context) {
        if (context.state !== 'running') {
          context.resume().catch(function () {});
        }

        return;
      }

      if (video.muted && DefoldVideo.wants_sound) {
        video.muted = false;
        DefoldVideo.play();
      }
    },

    // A hidden tab stops the game, and the video waits for it together with the sound
    on_visibility: function () {
      const video = DefoldVideo.video;

      if (!DefoldVideo.url || video.ended) {
        return;
      }

      if (document.hidden) {
        video.pause();

        return;
      }

      DefoldVideo.play();
    },

    // A pause the game did not ask for (media keys, a headset): the video is watched to the end
    on_pause: function () {
      const video = DefoldVideo.video;

      if (!DefoldVideo.url || video.ended || document.hidden) {
        return;
      }

      setTimeout(function () {
        if (DefoldVideo.url && video.paused && !video.ended && !document.hidden) {
          DefoldVideo.play();
        }
      }, 0);
    },

    // The browser may refuse sound: then the video plays muted until the first tap
    play: function () {
      const video = DefoldVideo.video;
      const promise = video.play();

      if (!promise || !promise.catch) {
        return;
      }

      promise.catch(function (error) {
        if (!DefoldVideo.url || !error || error.name !== 'NotAllowedError') {
          return;
        }

        if (video.muted) {
          DefoldVideo.fail(DefoldVideo.ERROR.AUTOPLAY, 0);

          return;
        }

        video.muted = true;

        const retry = video.play();

        if (!retry || !retry.catch) {
          return;
        }

        retry.catch(function (retry_error) {
          if (DefoldVideo.url && retry_error && retry_error.name === 'NotAllowedError') {
            DefoldVideo.fail(DefoldVideo.ERROR.AUTOPLAY, 0);
          }
        });
      });
    },

    is_new_frame: function (video) {
      if (!DefoldVideo.has_frame) {
        return true;
      }

      if (DefoldVideo.frame_count > 0) {
        return DefoldVideo.is_frame_dirty;
      }

      return video.currentTime !== DefoldVideo.last_time;
    },

    copy: function (gl, texture, video) {
      const width = video.videoWidth;
      const height = video.videoHeight;
      const allocated = DefoldVideo.allocated;

      gl.bindTexture(gl.TEXTURE_2D, texture);
      // Rows of a frame go top down, rows of engine textures bottom up
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true);

      if (allocated && allocated.texture === texture && allocated.width === width && allocated.height === height) {
        gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, gl.RGBA, gl.UNSIGNED_BYTE, video);
      } else {
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, video);

        DefoldVideo.allocated = {
          texture: texture,
          width: width,
          height: height,
        };
      }
    },
  },

  DefoldVideo_Init: function (cors_bypass, web_audio) {
    DefoldVideo.web_audio = !!web_audio;
    DefoldVideo.cors_bypass = !!cors_bypass;
    DefoldVideo.element();
  },

  DefoldVideo_Open: function (curl, muted) {
    const video = DefoldVideo.element();
    const url = UTF8ToString(curl);

    if (!url) {
      return 0;
    }

    DefoldVideo.reset();
    DefoldVideo.url = url;
    DefoldVideo.wants_sound = !muted;

    DefoldVideo.audio_context = DefoldVideo.web_audio && !muted ? DefoldVideo.create_audio(video) : null;
    video.muted = !!DefoldVideo.audio_context || !!muted;

    video.src = DefoldVideo.source_url(url);
    video.load();

    if (!document.hidden) {
      DefoldVideo.play();
    }

    return 1;
  },

  DefoldVideo_Seek: function (time) {
    const video = DefoldVideo.video;

    if (!video || !DefoldVideo.url) {
      return;
    }

    video.currentTime = time;

    if (video.paused && !document.hidden) {
      DefoldVideo.play();
    }
  },

  DefoldVideo_Close: function () {
    const video = DefoldVideo.video;

    DefoldVideo.close_audio();
    DefoldVideo.url = '';
    DefoldVideo.reset();

    if (!video) {
      return;
    }

    video.pause();
    video.removeAttribute('src');
    // Without load() the element would keep loading the closed video
    video.load();
  },

  // Order of the fields matches PollField in platform_web.cpp
  DefoldVideo_Poll: function (out) {
    const video = DefoldVideo.video;
    const is_open = !!(video && DefoldVideo.url);
    const duration = is_open && isFinite(video.duration) ? video.duration : 0;
    const values = [
      is_open ? video.currentTime : 0,
      duration,
      is_open ? video.videoWidth : 0,
      is_open ? video.videoHeight : 0,
      is_open && video.ended ? 1 : 0,
      is_open && DefoldVideo.is_muted() ? 1 : 0,
      DefoldVideo.has_frame ? 1 : 0,
      DefoldVideo.error,
      DefoldVideo.code,
    ];

    for (let i = 0; i < values.length; i++) {
      HEAPF64[(out >> 3) + i] = values[i];
    }
  },

  // A frame goes into the texture only when it is new. The texture binding is put back as it was: the engine
  // remembers its own and does not bind it again
  DefoldVideo_Upload: function (gl_name) {
    const video = DefoldVideo.video;

    if (!video || !DefoldVideo.url || DefoldVideo.error) {
      return 0;
    }

    if (video.readyState < DefoldVideo.HAVE_CURRENT_DATA || !video.videoWidth || !video.videoHeight) {
      return 0;
    }

    if (!DefoldVideo.is_new_frame(video)) {
      return 0;
    }

    const gl = GL.currentContext ? GL.currentContext.GLctx : null;
    const texture = GL.textures[gl_name];

    if (!gl || !texture) {
      DefoldVideo.fail(DefoldVideo.ERROR.TEXTURE, 0);

      return 0;
    }

    const previous = gl.getParameter(gl.TEXTURE_BINDING_2D);
    let is_copied = true;

    try {
      DefoldVideo.copy(gl, texture, video);
    } catch (error) {
      is_copied = false;
      DefoldVideo.fail(error && error.name === 'SecurityError' ? DefoldVideo.ERROR.CORS : DefoldVideo.ERROR.TEXTURE, 0);
    }

    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
    gl.bindTexture(gl.TEXTURE_2D, previous);

    if (!is_copied) {
      return 0;
    }

    DefoldVideo.has_frame = true;
    DefoldVideo.is_frame_dirty = false;
    DefoldVideo.last_time = video.currentTime;

    return 1;
  },

  // Into the plain browser cache, by a request of the same mode as the video (CORS without cookies), else the video
  // does not get it. Not on Save-Data or a slow network: the video can wait
  DefoldVideo_Prefetch: function (curl) {
    const source = UTF8ToString(curl);
    const connection = navigator.connection;

    if (!source || DefoldVideo.prefetched[source]) {
      return 0;
    }

    if (connection && (connection.saveData || /2g/.test(connection.effectiveType || ''))) {
      return 0;
    }

    DefoldVideo.prefetched[source] = true;

    const url = DefoldVideo.source_url(source);
    const link = document.createElement('link');

    if (link.relList && link.relList.supports && link.relList.supports('prefetch')) {
      link.rel = 'prefetch';
      link.as = 'video';
      link.crossOrigin = 'anonymous';
      link.href = url;

      document.head.appendChild(link);

      return 1;
    }

    fetch(url, { mode: 'cors', credentials: 'omit' }).catch(function () {});

    return 1;
  },
};

autoAddDeps(LibraryDefoldVideo, '$DefoldVideo');
mergeInto(LibraryManager.library, LibraryDefoldVideo);
