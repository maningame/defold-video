// Core of the extension (SPEC.md). Plain C++: the host tests build it without the engine.
#include "core.h"

namespace video
{

static const char* ERROR_NAMES[VIDEO_ERROR_COUNT] = {
    "",
    "timeout",
    "network",
    "decode",
    "source",
    "cors",
    "autoplay",
    "texture",
    "player",
    "stall",
};

const char* ErrorName(Error error)
{
    if (error <= VIDEO_ERROR_NONE || error >= VIDEO_ERROR_COUNT)
        return error == VIDEO_ERROR_NONE ? "" : "player";

    return ERROR_NAMES[error];
}

static double Clamp(double value, double low, double high)
{
    return value < low ? low : (value > high ? high : value);
}

// ---------------------------------------------------------------------------------------------------------------
// Honest view

void WatchStart(Watch* watch, double now)
{
    watch->clock = 0;
    watch->last = now;
}

// The clock follows the video but never runs faster than real time: a video stuck on loading does not get ahead,
// and later it has nothing to jump over. An end before the clock sends the video back to where it got honestly
WatchAction WatchStep(Watch* watch, double now, double time, double duration, bool is_ended, double* seek_to)
{
    double step = Clamp(now - watch->last, 0, WATCH_MAX_STEP);

    watch->last = now;

    if (time > watch->clock + step + WATCH_LEAD)
    {
        *seek_to = watch->clock;
        return WATCH_SEEK;
    }

    double clock = watch->clock + step;
    watch->clock = clock < time ? clock : time;

    if (!is_ended)
        return WATCH_NONE;

    if (watch->clock + WATCH_LEAD < duration)
    {
        *seek_to = watch->clock;
        return WATCH_SEEK;
    }

    return WATCH_ENDED;
}

// ---------------------------------------------------------------------------------------------------------------
// Prefetch plan

std::vector<std::string> PlanPrefetch(const std::vector<PrefetchItem>& items, double budget)
{
    std::vector<std::string> urls;
    double left = budget;

    for (size_t i = 0; i < items.size(); ++i)
    {
        const PrefetchItem& item = items[i];

        if (item.url.empty() || !(item.size > 0) || item.size > left)
            continue;

        bool seen = false;

        for (size_t j = 0; j < urls.size() && !seen; ++j)
            seen = urls[j] == item.url;

        if (seen)
            continue;

        left -= item.size;
        urls.push_back(item.url);
    }

    return urls;
}

// ---------------------------------------------------------------------------------------------------------------
// Stub

StubBackend::StubBackend() : m_Open(false), m_Polled(false), m_Last(0), m_Time(0), m_Duration(0), m_Muted(false)
{
}

Mode StubBackend::GetMode()
{
    return MODE_STUB;
}

bool StubBackend::Open(const std::string& url, const Options& options)
{
    (void)url;
    m_Open = true;
    m_Polled = false;
    m_Time = 0;
    m_Duration = options.duration > 0 ? options.duration : 0;
    m_Muted = options.muted;
    return true;
}

void StubBackend::Close()
{
    m_Open = false;
}

// Time of the stub runs like the clock of the honest view: a stopped app does not count
void StubBackend::Poll(double now, Playback* out)
{
    if (!m_Open)
        return;

    if (m_Polled)
        m_Time += Clamp(now - m_Last, 0, WATCH_MAX_STEP);

    m_Polled = true;
    m_Last = now;

    out->has_frame = true;
    out->time = m_Time < m_Duration ? m_Time : m_Duration;
    out->duration = m_Duration;
    out->is_ended = m_Time >= m_Duration;
    out->is_muted = m_Muted;
}

bool StubBackend::CanSeek()
{
    return false;
}

void StubBackend::Seek(double time)
{
    (void)time;
}

void StubBackend::Prefetch(const std::vector<std::string>& urls, double budget, bool unmetered_only)
{
    (void)urls;
    (void)budget;
    (void)unmetered_only;
}

bool StubBackend::IsCached(const std::string& url)
{
    (void)url;
    return false;
}

// ---------------------------------------------------------------------------------------------------------------
// Session

Core::Core()
    : m_Backend(0), m_NextSession(0), m_Session(0), m_Active(false), m_Fresh(false), m_Started(false), m_Ended(false),
      m_Last(0), m_Waited(0), m_Played(0), m_Stalled(0)
{
    m_Watch.clock = 0;
    m_Watch.last = 0;
}

void Core::SetBackend(Backend* backend)
{
    if (m_Active)
        Close();

    m_Backend = backend;
}

Mode Core::GetMode() const
{
    return m_Backend ? m_Backend->GetMode() : MODE_NONE;
}

uint32_t Core::Play(const std::string& url, const Options& options, double now)
{
    Mode mode = GetMode();

    if (mode == MODE_NONE || m_Active || url.empty())
        return 0;

    if (mode == MODE_TEXTURE && !options.has_texture)
        return 0;

    if (!m_Backend->Open(url, options))
        return 0;

    m_NextSession = m_NextSession + 1 == 0 ? 1 : m_NextSession + 1;
    m_Session = m_NextSession;
    m_Active = true;
    m_Fresh = true;
    m_Started = false;
    m_Ended = false;
    m_Last = now;
    m_Waited = 0;
    m_Played = 0;
    m_Stalled = 0;
    m_Options = options;
    m_Status = Playback();
    m_Status.is_muted = options.muted;
    WatchStart(&m_Watch, now);

    return m_Session;
}

void Core::Finish()
{
    if (!m_Active)
        return;

    m_Active = false;
    m_Backend->Close();
}

void Core::Close()
{
    Finish();
}

bool Core::IsActive() const
{
    return m_Active;
}

uint32_t Core::GetSession() const
{
    return m_Active ? m_Session : 0;
}

void Core::Push(std::vector<Event>* events, EventType type, Error error, int code)
{
    Event event;
    event.session = m_Session;
    event.type = type;
    event.error = error;
    event.code = code;
    event.width = m_Status.width;
    event.height = m_Status.height;
    event.duration = m_Status.duration;
    events->push_back(event);
}

void Core::Fail(std::vector<Event>* events, Error error, int code)
{
    Push(events, EVENT_ERROR, error, code);
    Finish();
}

void Core::Update(double now, std::vector<Event>* events)
{
    if (!m_Active)
        return;

    // Events never come in the frame of play: the caller has not even got the result yet
    if (m_Fresh)
    {
        m_Fresh = false;
        m_Last = now;
        m_Watch.last = now;
        return;
    }

    double step = Clamp(now - m_Last, 0, WATCH_MAX_STEP);
    m_Last = now;

    Playback status;
    status.is_muted = m_Status.is_muted;
    m_Backend->Poll(now, &status);

    // After the end the view is already counted: whatever the player does then (a failure back from the background) does
    // not take it back, the session keeps what it ended with and waits for close
    if (m_Ended)
        return;

    m_Status = status;

    if (status.error != VIDEO_ERROR_NONE)
    {
        Fail(events, status.error, status.code);
        return;
    }

    if (!m_Started)
    {
        if (!status.has_frame)
        {
            // Played to the end with nothing to see: a sound file, a video track the device cannot decode
            if (status.is_ended)
            {
                Fail(events, VIDEO_ERROR_SOURCE, 0);
                return;
            }

            m_Waited += step;

            if (m_Options.start_timeout > 0 && m_Waited >= m_Options.start_timeout)
                Fail(events, VIDEO_ERROR_TIMEOUT, 0);

            return;
        }

        m_Started = true;
        m_Played = status.time;
        // The time before the first frame is not a stall
        step = 0;
        Push(events, EVENT_STARTED, VIDEO_ERROR_NONE, 0);
    }

    double seek_to = 0;
    WatchAction action = status.is_ended ? WATCH_ENDED : WATCH_NONE;

    if (m_Options.strict && m_Backend->CanSeek())
        action = WatchStep(&m_Watch, now, status.time, status.duration, status.is_ended, &seek_to);

    if (action == WATCH_ENDED)
    {
        m_Ended = true;
        m_Backend->Finish();
        Push(events, EVENT_ENDED, VIDEO_ERROR_NONE, 0);
        return;
    }

    // The video stands still after its first frame: the network went away and the player reports nothing. A jump that
    // the honest view sends back is not a move, nor is the way back: a video held at its end would never stall
    if (action == WATCH_NONE && status.time != m_Played)
    {
        m_Played = status.time;
        m_Stalled = 0;
    }
    else
    {
        m_Stalled += step;

        if (m_Options.stall_timeout > 0 && m_Stalled >= m_Options.stall_timeout)
        {
            Fail(events, VIDEO_ERROR_STALL, 0);
            return;
        }
    }

    if (action == WATCH_SEEK)
        m_Backend->Seek(seek_to);
}

bool Core::GetState(State* out) const
{
    if (!m_Active)
        return false;

    out->mode = GetMode();
    out->time = m_Status.time;
    out->duration = m_Status.duration;
    out->width = m_Status.width;
    out->height = m_Status.height;
    out->is_started = m_Started;
    out->is_ended = m_Ended;
    out->is_muted = m_Status.is_muted;
    return true;
}

void Core::Prefetch(const std::vector<PrefetchItem>& items, double budget, bool unmetered_only)
{
    if (!m_Backend)
        return;

    m_Backend->Prefetch(PlanPrefetch(items, budget), budget, unmetered_only);
}

bool Core::IsCached(const std::string& url)
{
    return m_Backend && !url.empty() && m_Backend->IsCached(url);
}

} // namespace video
