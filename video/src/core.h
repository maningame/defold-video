// Core of the extension (SPEC.md): one session at a time, the start and stall timeouts, the honest view and the
// prefetch plan.
// No Lua and no engine here: the host tests build it alone, the platform comes in through Backend.
#pragma once

#include <stdint.h>
#include <string>
#include <vector>

namespace video
{

enum Mode
{
    MODE_NONE = 0,
    MODE_TEXTURE = 1,
    MODE_OVERLAY = 2,
    MODE_STUB = 3,
};

enum EventType
{
    EVENT_STARTED = 1,
    EVENT_ENDED = 2,
    EVENT_ERROR = 3,
};

// The VIDEO_ prefix is not decoration: on Windows dmsdk/sdk.h pulls in windows.h, whose winerror.h defines
// ERROR_TIMEOUT as a macro, and a plain ERROR_TIMEOUT here did not compile
enum Error
{
    VIDEO_ERROR_NONE = 0,
    VIDEO_ERROR_TIMEOUT,
    VIDEO_ERROR_NETWORK,
    VIDEO_ERROR_DECODE,
    VIDEO_ERROR_SOURCE,
    VIDEO_ERROR_CORS,
    VIDEO_ERROR_AUTOPLAY,
    VIDEO_ERROR_TEXTURE,
    VIDEO_ERROR_PLAYER,
    VIDEO_ERROR_STALL,
    VIDEO_ERROR_COUNT,
};

// Name of the error for Lua, "" for VIDEO_ERROR_NONE
const char* ErrorName(Error error);

struct Options
{
    uint64_t texture;
    bool has_texture;
    bool strict;
    double start_timeout;
    double stall_timeout;
    bool muted;
    double duration;    // the stub only

    Options()
        : texture(0), has_texture(false), strict(false), start_timeout(15), stall_timeout(15), muted(false),
          duration(4)
    {
    }
};

// What the backend knows about the open video, asked every frame
struct Playback
{
    bool has_frame;     // a frame is on screen
    bool is_ended;      // the player reached the end
    bool is_muted;
    double time;
    double duration;    // 0 when unknown
    int width;
    int height;
    Error error;
    int code;

    Playback() : has_frame(false), is_ended(false), is_muted(false), time(0), duration(0), width(0), height(0),
               error(VIDEO_ERROR_NONE), code(0) {}
};

struct Event
{
    uint32_t session;
    EventType type;
    Error error;
    int code;
    int width;
    int height;
    double duration;
};

struct State
{
    Mode mode;
    double time;
    double duration;
    int width;
    int height;
    bool is_started;
    bool is_ended;
    bool is_muted;
};

struct PrefetchItem
{
    std::string url;
    double size;        // bytes, 0 when unknown
};

// The platform. Every call comes from the engine thread
class Backend
{
public:
    virtual ~Backend() {}
    virtual Mode GetMode() = 0;
    // The video starts playing by itself; false when it cannot even start
    virtual bool Open(const std::string& url, const Options& options) = 0;
    // Stops the video and frees what Open took. No reports of this video come after it
    virtual void Close() = 0;
    // `now` is monotonic seconds. The web copies a new frame into the texture of the options here
    virtual void Poll(double now, Playback* out) = 0;
    virtual bool CanSeek() = 0;
    virtual void Seek(double time) = 0;
    // The core took the end of the video: it stays on its last frame until Close and never plays again
    virtual void Finish() {}
    // `budget` is for the real files: the sizes the urls were picked by are only what the game said
    virtual void Prefetch(const std::vector<std::string>& urls, double budget, bool unmetered_only) = 0;
    virtual bool IsCached(const std::string& url) = 0;
};

// Honest view: the clock of the session and what to do with the video this frame
static const double WATCH_LEAD = 1.0;       // the video may be ahead of the clock by this much
static const double WATCH_MAX_STEP = 0.5;   // the longest step of the clock in one frame

struct Watch
{
    double clock;
    double last;
};

enum WatchAction
{
    WATCH_NONE,
    WATCH_SEEK,
    WATCH_ENDED,
};

void WatchStart(Watch* watch, double now);
WatchAction WatchStep(Watch* watch, double now, double time, double duration, bool is_ended, double* seek_to);

// Urls to prefetch: in order, items with a size that fits in what is left of the budget
std::vector<std::string> PlanPrefetch(const std::vector<PrefetchItem>& items, double budget);

// MODE_STUB: nothing to see, the video "plays" for options.duration seconds
class StubBackend : public Backend
{
public:
    StubBackend();
    Mode GetMode();
    bool Open(const std::string& url, const Options& options);
    void Close();
    void Poll(double now, Playback* out);
    bool CanSeek();
    void Seek(double time);
    void Prefetch(const std::vector<std::string>& urls, double budget, bool unmetered_only);
    bool IsCached(const std::string& url);

private:
    bool m_Open;
    bool m_Polled;
    double m_Last;
    double m_Time;
    double m_Duration;
    bool m_Muted;
};

class Core
{
public:
    Core();

    // The backend stays owned by the caller. Null means MODE_NONE
    void SetBackend(Backend* backend);
    Mode GetMode() const;

    // 0 when the session did not start (SPEC.md, "play"), else the id of the session
    uint32_t Play(const std::string& url, const Options& options, double now);
    void Close();
    bool IsActive() const;
    uint32_t GetSession() const;

    // Events of this frame go to `events`, in order. A session opened during this frame is first polled next frame
    void Update(double now, std::vector<Event>* events);

    bool GetState(State* out) const;

    void Prefetch(const std::vector<PrefetchItem>& items, double budget, bool unmetered_only);
    bool IsCached(const std::string& url);

private:
    void Push(std::vector<Event>* events, EventType type, Error error, int code);
    void Fail(std::vector<Event>* events, Error error, int code);
    void Finish();

    Backend* m_Backend;
    uint32_t m_NextSession;
    uint32_t m_Session;
    bool m_Active;
    bool m_Fresh;
    bool m_Started;
    bool m_Ended;
    double m_Last;
    double m_Waited;
    double m_Played;    // time of the video when the view last went on
    double m_Stalled;   // how long it stands since then
    Options m_Options;
    Playback m_Status;
    Watch m_Watch;
};

} // namespace video
