// Web backend (SPEC.md, "Web"): the player is lib/web/library_video.js. Frames go into the texture of the game on
// every poll, so the engine update of the extension is what moves them.
#if defined(DM_PLATFORM_HTML5)

#include <dmsdk/sdk.h>

#include "platform.h"

extern "C" {
void DefoldVideo_Init(int cors_bypass, int web_audio);
int DefoldVideo_Open(const char* url, int muted);
void DefoldVideo_Close();
void DefoldVideo_Finish(uint32_t gl_name);
void DefoldVideo_Seek(double time);
void DefoldVideo_Poll(double* out);
int DefoldVideo_Upload(uint32_t gl_name);
int DefoldVideo_Prefetch(const char* url);
}

namespace video
{

// Order matches DefoldVideo_Poll in library_video.js
enum PollField
{
    POLL_TIME,
    POLL_DURATION,
    POLL_WIDTH,
    POLL_HEIGHT,
    POLL_IS_ENDED,
    POLL_IS_MUTED,
    POLL_HAS_FRAME,
    POLL_ERROR,
    POLL_CODE,
    POLL_COUNT,
};

// Codes match DefoldVideo.ERROR in library_video.js
enum WebError
{
    WEB_NONE,
    WEB_NETWORK,
    WEB_DECODE,
    WEB_SOURCE,
    WEB_CORS,
    WEB_AUTOPLAY,
    WEB_TEXTURE,
    WEB_PLAYER,
};

static Error ToError(int code)
{
    switch (code)
    {
    case WEB_NONE: return VIDEO_ERROR_NONE;
    case WEB_NETWORK: return VIDEO_ERROR_NETWORK;
    case WEB_DECODE: return VIDEO_ERROR_DECODE;
    case WEB_SOURCE: return VIDEO_ERROR_SOURCE;
    case WEB_CORS: return VIDEO_ERROR_CORS;
    case WEB_AUTOPLAY: return VIDEO_ERROR_AUTOPLAY;
    case WEB_TEXTURE: return VIDEO_ERROR_TEXTURE;
    default: return VIDEO_ERROR_PLAYER;
    }
}

// The handle is the one of resource.get_texture_info: a live texture the game keeps until close
static bool GetGLName(uint64_t handle, uint32_t* out)
{
    dmGraphics::HTexture texture = (dmGraphics::HTexture)handle;
    void* native = 0;

    if (!texture || dmGraphics::GetTextureHandle(texture, &native) != dmGraphics::HANDLE_RESULT_OK || !native)
        return false;

    *out = *(uint32_t*)native;
    return *out != 0;
}

class WebBackend : public Backend
{
public:
    WebBackend(const Settings& settings) : m_Open(false)
    {
        DefoldVideo_Init(settings.cors_bypass, settings.web_audio);
    }

    Mode GetMode()
    {
        return MODE_TEXTURE;
    }

    bool Open(const std::string& url, const Options& options)
    {
        m_Options = options;
        m_Open = DefoldVideo_Open(url.c_str(), options.muted ? 1 : 0) != 0;
        return m_Open;
    }

    void Close()
    {
        if (m_Open)
            DefoldVideo_Close();

        m_Open = false;
    }

    void Poll(double now, Playback* out)
    {
        (void)now;

        if (!m_Open)
            return;

        uint32_t gl_name = 0;

        if (!GetGLName(m_Options.texture, &gl_name))
        {
            out->error = VIDEO_ERROR_TEXTURE;
            return;
        }

        DefoldVideo_Upload(gl_name);

        double values[POLL_COUNT] = {};
        DefoldVideo_Poll(values);

        out->time = values[POLL_TIME];
        out->duration = values[POLL_DURATION];
        out->width = (int)values[POLL_WIDTH];
        out->height = (int)values[POLL_HEIGHT];
        out->is_ended = values[POLL_IS_ENDED] != 0;
        out->is_muted = values[POLL_IS_MUTED] != 0;
        out->has_frame = values[POLL_HAS_FRAME] != 0;
        out->error = ToError((int)values[POLL_ERROR]);
        out->code = (int)values[POLL_CODE];
    }

    bool CanSeek()
    {
        return true;
    }

    void Seek(double time)
    {
        if (m_Open)
            DefoldVideo_Seek(time);
    }

    // Media keys and the media controls of the browser can play an ended element again, from the start and with sound.
    // The texture keeps the last frame, so the element is let go
    void Finish()
    {
        uint32_t gl_name = 0;

        if (m_Open && GetGLName(m_Options.texture, &gl_name))
            DefoldVideo_Finish(gl_name);
    }

    // The browser cache has limits of its own, the budget only picked the urls
    void Prefetch(const std::vector<std::string>& urls, double budget, bool unmetered_only)
    {
        (void)budget;
        (void)unmetered_only;

        for (size_t i = 0; i < urls.size(); ++i)
            DefoldVideo_Prefetch(urls[i].c_str());
    }

    bool IsCached(const std::string& url)
    {
        (void)url;
        return false;
    }

private:
    bool m_Open;
    Options m_Options;
};

Backend* PlatformCreate(const Settings& settings)
{
    return new WebBackend(settings);
}

void PlatformDestroy(Backend* backend)
{
    if (backend)
        backend->Close();

    delete backend;
}

} // namespace video

#endif
