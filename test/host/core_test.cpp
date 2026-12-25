// Host tests of the core (SPEC.md): sessions, events, the start and stall timeouts, the honest view, the prefetch plan
// and the stub, with a fake backend and a fake clock.
#include <math.h>
#include <stdio.h>
#include <string>
#include <vector>

#include "../../video/src/core.h"

using namespace video;

static int g_Total = 0;
static int g_Failed = 0;

#define CHECK(cond)                                                                                                    \
    do                                                                                                                 \
    {                                                                                                                  \
        ++g_Total;                                                                                                     \
        if (!(cond))                                                                                                   \
        {                                                                                                              \
            ++g_Failed;                                                                                                \
            printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);                                                     \
        }                                                                                                              \
    } while (0)

static bool Near(double a, double b)
{
    return fabs(a - b) < 1e-9;
}

class FakeBackend : public Backend
{
public:
    Mode mode;
    bool accept;
    bool can_seek;
    bool is_open;
    bool ignore_seek;       // the player takes the seek and stays where it was
    int opened;
    int closed;
    int finished;
    std::string url;
    Options options;
    Playback status;
    std::vector<double> seeks;
    std::vector<std::string> prefetched;
    double budget;
    bool unmetered_only;
    std::vector<std::string> cached;

    FakeBackend(Mode mode) : mode(mode), accept(true), can_seek(true), is_open(false), ignore_seek(false), opened(0),
                             closed(0), finished(0), budget(0), unmetered_only(false) {}

    Mode GetMode() { return mode; }

    bool Open(const std::string& u, const Options& o)
    {
        if (!accept)
            return false;

        url = u;
        options = o;
        is_open = true;
        status = Playback();
        ++opened;
        return true;
    }

    void Close()
    {
        is_open = false;
        ++closed;
    }

    void Poll(double now, Playback* out)
    {
        (void)now;
        *out = status;
    }

    bool CanSeek() { return can_seek; }

    void Seek(double time)
    {
        seeks.push_back(time);

        if (ignore_seek)
            return;

        status.time = time;
        status.is_ended = false;
    }

    void Finish() { ++finished; }

    void Prefetch(const std::vector<std::string>& urls, double b, bool u)
    {
        prefetched = urls;
        budget = b;
        unmetered_only = u;
    }

    bool IsCached(const std::string& u)
    {
        for (size_t i = 0; i < cached.size(); ++i)
        {
            if (cached[i] == u)
                return true;
        }

        return false;
    }
};

static Options TextureOptions()
{
    Options options;
    options.texture = 42;
    options.has_texture = true;
    return options;
}

static std::vector<Event> Step(Core& core, double now)
{
    std::vector<Event> events;
    core.Update(now, &events);
    return events;
}

static void TestErrorNames()
{
    CHECK(std::string(ErrorName(VIDEO_ERROR_NONE)) == "");
    CHECK(std::string(ErrorName(VIDEO_ERROR_TIMEOUT)) == "timeout");
    CHECK(std::string(ErrorName(VIDEO_ERROR_NETWORK)) == "network");
    CHECK(std::string(ErrorName(VIDEO_ERROR_DECODE)) == "decode");
    CHECK(std::string(ErrorName(VIDEO_ERROR_SOURCE)) == "source");
    CHECK(std::string(ErrorName(VIDEO_ERROR_CORS)) == "cors");
    CHECK(std::string(ErrorName(VIDEO_ERROR_AUTOPLAY)) == "autoplay");
    CHECK(std::string(ErrorName(VIDEO_ERROR_TEXTURE)) == "texture");
    CHECK(std::string(ErrorName(VIDEO_ERROR_PLAYER)) == "player");
    CHECK(std::string(ErrorName(VIDEO_ERROR_STALL)) == "stall");
    CHECK(std::string(ErrorName(VIDEO_ERROR_COUNT)) == "player");
}

static void TestPlayRules()
{
    Core none;
    CHECK(none.GetMode() == MODE_NONE);
    CHECK(none.Play("a.mp4", Options(), 0) == 0);
    CHECK(!none.IsActive());
    CHECK(!none.IsCached("a.mp4"));

    FakeBackend web(MODE_TEXTURE);
    Core core;
    core.SetBackend(&web);
    CHECK(core.GetMode() == MODE_TEXTURE);

    // The texture mode needs a texture, every mode needs a url
    CHECK(core.Play("a.mp4", Options(), 0) == 0);
    CHECK(core.Play("", TextureOptions(), 0) == 0);
    CHECK(web.opened == 0);

    uint32_t first = core.Play("a.mp4", TextureOptions(), 0);
    CHECK(first != 0);
    CHECK(core.IsActive());
    CHECK(core.GetSession() == first);
    CHECK(web.url == "a.mp4");
    CHECK(web.options.texture == 42);

    // One session at a time
    CHECK(core.Play("b.mp4", TextureOptions(), 0) == 0);
    CHECK(web.opened == 1);

    core.Close();
    CHECK(!core.IsActive());
    CHECK(core.GetSession() == 0);
    CHECK(web.closed == 1);
    core.Close();
    CHECK(web.closed == 1);

    uint32_t second = core.Play("b.mp4", TextureOptions(), 0);
    CHECK(second != 0 && second != first);
    core.Close();

    // The backend may refuse
    web.accept = false;
    CHECK(core.Play("c.mp4", TextureOptions(), 0) == 0);
    CHECK(!core.IsActive());

    // The overlay needs no texture
    FakeBackend android(MODE_OVERLAY);
    Core overlay;
    overlay.SetBackend(&android);
    CHECK(overlay.Play("a.mp4", Options(), 0) != 0);
    overlay.SetBackend(0);
    CHECK(android.closed == 1);
    CHECK(overlay.GetMode() == MODE_NONE);
}

static void TestEvents()
{
    FakeBackend web(MODE_TEXTURE);
    Core core;
    core.SetBackend(&web);
    uint32_t session = core.Play("a.mp4", TextureOptions(), 10);

    // Nothing in the frame of play, even when the backend already has a frame
    web.status.has_frame = true;
    web.status.width = 640;
    web.status.height = 360;
    web.status.duration = 15;
    CHECK(Step(core, 10).empty());

    std::vector<Event> events = Step(core, 10.016);
    CHECK(events.size() == 1);
    CHECK(events[0].type == EVENT_STARTED);
    CHECK(events[0].session == session);
    CHECK(events[0].width == 640 && events[0].height == 360);
    CHECK(Near(events[0].duration, 15));

    web.status.time = 5;
    CHECK(Step(core, 10.032).empty());

    State state;
    CHECK(core.GetState(&state));
    CHECK(state.mode == MODE_TEXTURE);
    CHECK(Near(state.time, 5));
    CHECK(state.is_started && !state.is_ended);

    web.status.time = 15;
    web.status.is_ended = true;
    events = Step(core, 10.048);
    CHECK(events.size() == 1 && events[0].type == EVENT_ENDED);
    CHECK(Near(events[0].duration, 15));

    // The session stays after the end, once
    CHECK(core.IsActive());
    CHECK(Step(core, 10.064).empty());
    CHECK(core.GetState(&state) && state.is_ended);

    // A failure after the end does not take the view back
    web.status.error = VIDEO_ERROR_PLAYER;
    CHECK(Step(core, 10.08).empty());
    CHECK(core.IsActive());

    core.Close();
    CHECK(!core.GetState(&state));
}

static void TestErrors()
{
    FakeBackend web(MODE_TEXTURE);
    Core core;
    core.SetBackend(&web);

    core.Play("a.mp4", TextureOptions(), 0);
    Step(core, 0);
    web.status.error = VIDEO_ERROR_CORS;
    web.status.code = 0;
    std::vector<Event> events = Step(core, 0.1);
    CHECK(events.size() == 1 && events[0].type == EVENT_ERROR && events[0].error == VIDEO_ERROR_CORS);
    CHECK(!core.IsActive());
    CHECK(web.closed == 1);

    // An error after the start
    core.Play("a.mp4", TextureOptions(), 1);
    Step(core, 1);
    web.status.has_frame = true;
    CHECK(Step(core, 1.1).size() == 1);
    web.status.error = VIDEO_ERROR_NETWORK;
    web.status.code = 2;
    events = Step(core, 1.2);
    CHECK(events.size() == 1 && events[0].error == VIDEO_ERROR_NETWORK && events[0].code == 2);
    CHECK(!core.IsActive());

    // An error and a frame in the same poll: the error wins
    core.Play("a.mp4", TextureOptions(), 2);
    Step(core, 2);
    web.status.has_frame = true;
    web.status.error = VIDEO_ERROR_DECODE;
    events = Step(core, 2.1);
    CHECK(events.size() == 1 && events[0].type == EVENT_ERROR && events[0].error == VIDEO_ERROR_DECODE);
}

static void TestTimeout()
{
    FakeBackend android(MODE_OVERLAY);
    Core core;
    core.SetBackend(&android);

    Options options;
    options.start_timeout = 2;
    core.Play("a.mp4", options, 0);
    Step(core, 0);

    double now = 0;
    bool fired = false;

    for (int i = 0; i < 20 && !fired; ++i)
    {
        now += 0.1;
        std::vector<Event> events = Step(core, now);
        fired = !events.empty();

        if (fired)
            CHECK(events[0].type == EVENT_ERROR && events[0].error == VIDEO_ERROR_TIMEOUT);
    }

    CHECK(fired);
    CHECK(now > 1.9 && now < 2.05);
    CHECK(!core.IsActive());
    CHECK(android.closed == 1);

    // A paused app does not count: one long frame is at most half a second
    core.Play("a.mp4", options, 100);
    Step(core, 100);
    CHECK(Step(core, 160).empty());
    CHECK(Step(core, 161).empty());
    CHECK(Step(core, 161.5).empty());
    CHECK(Step(core, 162).size() == 1);

    // 0 turns it off
    options.start_timeout = 0;
    core.Play("a.mp4", options, 200);
    Step(core, 200);

    for (int i = 1; i <= 200; ++i)
        CHECK(Step(core, 200 + i * 0.5).empty());

    CHECK(core.IsActive());
    android.status.has_frame = true;
    CHECK(Step(core, 400).size() == 1);
    core.Close();

    // The first frame in time cancels it
    options.start_timeout = 1;
    core.Play("a.mp4", options, 500);
    Step(core, 500);
    Step(core, 500.5);
    android.status.has_frame = true;
    std::vector<Event> events = Step(core, 500.9);
    CHECK(events.size() == 1 && events[0].type == EVENT_STARTED);
    android.status.has_frame = true;
    CHECK(Step(core, 505).empty());
    CHECK(core.IsActive());
}

// A started video whose time stands still: an error after stall_timeout seconds of engine frames
static void TestStall()
{
    FakeBackend android(MODE_OVERLAY);
    Core core;
    core.SetBackend(&android);

    Options options;
    options.stall_timeout = 2;
    core.Play("a.mp4", options, 0);
    Step(core, 0);
    android.status.has_frame = true;
    CHECK(Step(core, 0.1).size() == 1);

    // A playing video is never a stall
    double now = 0.1;

    for (int i = 0; i < 100; ++i)
    {
        now += 0.1;
        android.status.time += 0.1;
        CHECK(Step(core, now).empty());
    }

    // It stands still: the error comes after two seconds of frames
    bool fired = false;
    double stood = now;

    for (int i = 0; i < 40 && !fired; ++i)
    {
        now += 0.1;
        std::vector<Event> events = Step(core, now);
        fired = !events.empty();

        if (fired)
            CHECK(events.size() == 1 && events[0].type == EVENT_ERROR && events[0].error == VIDEO_ERROR_STALL);
    }

    CHECK(fired);
    CHECK(now - stood > 1.95 && now - stood < 2.15);
    CHECK(!core.IsActive());
    CHECK(android.closed == 1);

    // A paused app does not count: one long frame is at most half a second, and a move starts the count again
    android.status = Playback();
    core.Play("a.mp4", options, 100);
    Step(core, 100);
    android.status.has_frame = true;
    android.status.time = 3;
    CHECK(Step(core, 100.1).size() == 1);
    CHECK(Step(core, 160).empty());
    CHECK(Step(core, 161).empty());
    CHECK(Step(core, 161.5).empty());
    android.status.time = 3.5;
    CHECK(Step(core, 162).empty());
    CHECK(Step(core, 162.5).empty());
    CHECK(Step(core, 163).empty());
    CHECK(Step(core, 163.5).empty());
    std::vector<Event> events = Step(core, 164);
    CHECK(events.size() == 1 && events[0].error == VIDEO_ERROR_STALL);

    // Before the first frame only the start timeout counts
    android.status = Playback();
    options.start_timeout = 0;
    core.Play("a.mp4", options, 200);
    Step(core, 200);

    for (int i = 1; i <= 40; ++i)
        CHECK(Step(core, 200 + i * 0.5).empty());

    CHECK(core.IsActive());
    core.Close();

    // 0 turns it off
    android.status = Playback();
    options.start_timeout = 15;
    options.stall_timeout = 0;
    core.Play("a.mp4", options, 300);
    Step(core, 300);
    android.status.has_frame = true;
    CHECK(Step(core, 300.1).size() == 1);

    for (int i = 1; i <= 100; ++i)
        CHECK(Step(core, 300.1 + i * 0.5).empty());

    CHECK(core.IsActive());
    core.Close();

    // After the end the video stands on its last frame and waits for close
    android.status = Playback();
    options.stall_timeout = 1;
    core.Play("a.mp4", options, 400);
    Step(core, 400);
    android.status.has_frame = true;
    android.status.time = 5;
    android.status.is_ended = true;
    events = Step(core, 400.1);
    CHECK(events.size() == 2 && events[0].type == EVENT_STARTED && events[1].type == EVENT_ENDED);

    for (int i = 1; i <= 20; ++i)
        CHECK(Step(core, 400.1 + i * 0.5).empty());

    CHECK(core.IsActive());
    core.Close();

    // The honest view sends a video ahead of its clock back: that is a move, not a stall
    FakeBackend web(MODE_TEXTURE);
    core.SetBackend(&web);
    options = TextureOptions();
    options.strict = true;
    options.stall_timeout = 1;
    core.Play("a.mp4", options, 500);
    Step(core, 500);
    web.status.has_frame = true;
    web.status.duration = 60;
    CHECK(Step(core, 500.1).size() == 1);

    now = 500.1;
    web.status.time = 30;
    now += 0.1;
    CHECK(Step(core, now).empty());
    CHECK(web.seeks.size() == 1);

    for (int i = 0; i < 30; ++i)
    {
        now += 0.1;
        web.status.time += 0.1;
        CHECK(Step(core, now).empty());
    }

    CHECK(web.seeks.size() == 1);
    CHECK(core.IsActive());

    // A video held ahead of the clock on every frame does not play at all: it stalls
    fired = false;

    for (int i = 0; i < 20 && !fired; ++i)
    {
        now += 0.1;
        web.status.time = 50;
        fired = !Step(core, now).empty();
    }

    CHECK(fired);
    CHECK(!core.IsActive());
}

// The first frame starts the count: the wait before it belongs to the start timeout
static void TestStallFromStart()
{
    FakeBackend android(MODE_OVERLAY);
    Core core;
    core.SetBackend(&android);

    Options options;
    options.stall_timeout = 0.25;
    core.Play("a.mp4", options, 0);
    Step(core, 0);
    android.status.has_frame = true;
    std::vector<Event> events = Step(core, 0.30);
    CHECK(events.size() == 1 && events[0].type == EVENT_STARTED);
    CHECK(core.IsActive());
    CHECK(Step(core, 0.50).empty());
    events = Step(core, 0.56);
    CHECK(events.size() == 1 && events[0].error == VIDEO_ERROR_STALL);
}

// Runs a strict session of a 10 s video that is always at its end; returns the time of the terminal event, -1 without
// one in `limit` seconds
static double RunHeldAtEnd(bool ignore_seek, double stall_timeout, double step, double limit, Error* error, size_t* seeks)
{
    FakeBackend web(MODE_TEXTURE);
    web.ignore_seek = ignore_seek;
    Core core;
    core.SetBackend(&web);
    Options options = TextureOptions();
    options.strict = true;
    options.stall_timeout = stall_timeout;
    core.Play("a.mp4", options, 0);
    Step(core, 0);
    *error = VIDEO_ERROR_NONE;
    double fired = -1;

    for (int i = 1; i * step <= limit && fired < 0; ++i)
    {
        // On every second poll the video is where the core sent it, on the others at the end again
        if (ignore_seek || i % 2)
        {
            web.status.has_frame = true;
            web.status.duration = 10;
            web.status.time = 10;
            web.status.is_ended = true;
        }

        std::vector<Event> events = Step(core, i * step);

        for (size_t j = 0; j < events.size(); ++j)
        {
            CHECK(events[j].type != EVENT_ENDED);

            if (events[j].type == EVENT_ERROR)
            {
                fired = i * step;
                *error = events[j].error;
            }
        }
    }

    *seeks = web.seeks.size();
    CHECK(core.IsActive() == (fired < 0));
    return fired;
}

// An end that comes too early again and again never becomes a view, and the session does not hang on it
static void TestStrictHeldAtEnd()
{
    Error error;
    size_t seeks;

    double fired = RunHeldAtEnd(true, 2, 0.1, 10, &error, &seeks);
    CHECK(error == VIDEO_ERROR_STALL);
    CHECK(fired > 2 && fired < 2.35);
    CHECK(seeks > 0);

    // The seek works, and the end is back on the next frame: the time jumps, the view does not go on
    fired = RunHeldAtEnd(false, 2, 0.1, 10, &error, &seeks);
    CHECK(error == VIDEO_ERROR_STALL);
    CHECK(fired > 2 && fired < 2.35);

    // At a low frame rate the same: a frame counts as at most half a second
    fired = RunHeldAtEnd(true, 2, 1, 30, &error, &seeks);
    CHECK(error == VIDEO_ERROR_STALL);
    CHECK(fired >= 4 && fired <= 6);

    // 0 turns the count off here too
    fired = RunHeldAtEnd(true, 0, 0.1, 60, &error, &seeks);
    CHECK(fired < 0 && error == VIDEO_ERROR_NONE);
}

// One early end (the console) is sent back once and the view goes on to an honest end
static void TestStrictEarlyEndOnce()
{
    FakeBackend web(MODE_TEXTURE);
    Core core;
    core.SetBackend(&web);
    Options options = TextureOptions();
    options.strict = true;
    options.stall_timeout = 1;
    core.Play("a.mp4", options, 0);
    Step(core, 0);
    web.status.has_frame = true;
    web.status.duration = 3;
    double now = 0;
    double ended_at = 0;

    for (int i = 1; i <= 100 && !ended_at; ++i)
    {
        now += 0.1;
        web.status.time = web.status.time + 0.1 > 3 ? 3 : web.status.time + 0.1;

        if (i == 5)
            web.status.time = 3;

        web.status.is_ended = web.status.time >= 3;
        std::vector<Event> events = Step(core, now);

        for (size_t j = 0; j < events.size(); ++j)
        {
            CHECK(events[j].type != EVENT_ERROR);

            if (events[j].type == EVENT_ENDED)
                ended_at = now;
        }
    }

    CHECK(web.seeks.size() == 1);
    CHECK(ended_at > 1.9);
    CHECK(web.finished == 1);
}

// The end without a single frame is not a view: a sound file, a video track that cannot be decoded
static void TestEndWithoutFrame()
{
    for (int strict = 0; strict < 2; ++strict)
    {
        FakeBackend web(MODE_TEXTURE);
        Core core;
        core.SetBackend(&web);
        Options options = TextureOptions();
        options.strict = strict != 0;
        options.start_timeout = 0;      // nothing else would end this session
        core.Play("a.mp3", options, 0);
        Step(core, 0);
        web.status.time = 1;
        web.status.duration = 1;
        CHECK(Step(core, 0.1).empty());
        web.status.is_ended = true;
        std::vector<Event> events = Step(core, 0.2);
        CHECK(events.size() == 1 && events[0].type == EVENT_ERROR && events[0].error == VIDEO_ERROR_SOURCE);
        CHECK(!core.IsActive());
        CHECK(web.closed == 1 && web.finished == 0);
        CHECK(Step(core, 0.3).empty());
    }
}

// After the end the session shows what it ended with, whatever the player does then
static void TestFrozenAfterEnd()
{
    FakeBackend web(MODE_TEXTURE);
    Core core;
    core.SetBackend(&web);
    core.Play("a.mp4", TextureOptions(), 0);
    Step(core, 0);
    web.status.has_frame = true;
    web.status.width = 640;
    web.status.time = 4;
    web.status.duration = 4;
    web.status.is_ended = true;
    CHECK(Step(core, 0.1).size() == 2);
    CHECK(web.finished == 1);

    web.status = Playback();
    CHECK(Step(core, 0.2).empty());
    web.status.is_ended = true;
    web.status.error = VIDEO_ERROR_NETWORK;
    CHECK(Step(core, 0.3).empty());
    State state;
    CHECK(core.GetState(&state));
    CHECK(state.is_ended && Near(state.time, 4) && Near(state.duration, 4) && state.width == 640);
    CHECK(web.finished == 1);
    core.Close();
    CHECK(web.closed == 1);
}

static void TestWatch()
{
    Watch watch;
    double seek_to = -1;
    WatchStart(&watch, 0);

    // Plays along with real time
    CHECK(WatchStep(&watch, 0.5, 0.5, 10, false, &seek_to) == WATCH_NONE);
    CHECK(Near(watch.clock, 0.5));

    // Ahead by up to a second is the uneven step of the browser
    CHECK(WatchStep(&watch, 1.0, 2.0, 10, false, &seek_to) == WATCH_NONE);
    CHECK(Near(watch.clock, 1.0));

    // Further is a seek: back to the clock
    CHECK(WatchStep(&watch, 1.1, 5, 10, false, &seek_to) == WATCH_SEEK);
    CHECK(Near(seek_to, 1.0));
    CHECK(Near(watch.clock, 1.0));

    // A stuck video does not move the clock ahead of it
    WatchStart(&watch, 0);
    for (int i = 1; i <= 10; ++i)
        CHECK(WatchStep(&watch, i * 0.1, 0, 10, false, &seek_to) == WATCH_NONE);
    CHECK(Near(watch.clock, 0));

    // A long frame (hidden tab) counts as half a second
    WatchStart(&watch, 0);
    CHECK(WatchStep(&watch, 30, 0.4, 10, false, &seek_to) == WATCH_NONE);
    CHECK(Near(watch.clock, 0.4));
    CHECK(WatchStep(&watch, 60, 3, 10, false, &seek_to) == WATCH_SEEK);
    CHECK(Near(seek_to, 0.4));

    // A clock going back does not count either
    WatchStart(&watch, 10);
    CHECK(WatchStep(&watch, 9, 0.5, 10, false, &seek_to) == WATCH_NONE);
    CHECK(Near(watch.clock, 0));

    // The end counts only when the clock is close to it
    WatchStart(&watch, 0);
    watch.clock = 8.5;
    watch.last = 0;
    CHECK(WatchStep(&watch, 0.1, 9.0, 10, true, &seek_to) == WATCH_SEEK);
    CHECK(Near(seek_to, 8.6));
    watch.clock = 9.2;
    watch.last = 0;
    CHECK(WatchStep(&watch, 0.1, 10.0, 10, true, &seek_to) == WATCH_ENDED);

    // Unknown duration: the end is the end
    WatchStart(&watch, 0);
    CHECK(WatchStep(&watch, 0.1, 0.1, 0, true, &seek_to) == WATCH_ENDED);
}

// A whole strict session: the console seeks to the end, the core sends the video back and the end waits for the clock
static void TestStrictSession()
{
    FakeBackend web(MODE_TEXTURE);
    Core core;
    core.SetBackend(&web);

    Options options = TextureOptions();
    options.strict = true;
    core.Play("a.mp4", options, 0);
    Step(core, 0);

    web.status.has_frame = true;
    web.status.duration = 10;
    double now = 0;
    double time = 0;
    bool started = false;
    bool ended = false;
    double ended_at = 0;
    bool cheated = false;

    for (int frame = 1; frame <= 1000 && !ended; ++frame)
    {
        now += 0.05;
        time += 0.05;

        // At 3 s the player jumps to the end
        if (!cheated && now >= 3)
        {
            cheated = true;
            time = 10;
        }

        web.status.time = time > 10 ? 10 : time;
        web.status.is_ended = time >= 10;
        size_t seeks = web.seeks.size();
        std::vector<Event> events = Step(core, now);

        if (web.seeks.size() > seeks)
            time = web.seeks.back();

        for (size_t i = 0; i < events.size(); ++i)
        {
            if (events[i].type == EVENT_STARTED)
                started = true;

            if (events[i].type == EVENT_ENDED)
            {
                ended = true;
                ended_at = now;
            }
        }
    }

    CHECK(started);
    CHECK(cheated);
    CHECK(!web.seeks.empty());
    CHECK(web.seeks[0] > 2.8 && web.seeks[0] < 3.1);
    CHECK(ended);
    CHECK(ended_at >= 9 - 1e-9);

    // Strict on a backend that cannot seek: the plain end
    FakeBackend android(MODE_OVERLAY);
    android.can_seek = false;
    Core overlay;
    overlay.SetBackend(&android);
    Options strict;
    strict.strict = true;
    overlay.Play("a.mp4", strict, 0);
    Step(overlay, 0);
    android.status.has_frame = true;
    android.status.time = 10;
    android.status.duration = 10;
    android.status.is_ended = true;
    std::vector<Event> events = Step(overlay, 0.1);
    CHECK(events.size() == 2 && events[0].type == EVENT_STARTED && events[1].type == EVENT_ENDED);
    CHECK(android.seeks.empty());

    // Without strict the console wins: the end comes at once
    FakeBackend plain(MODE_TEXTURE);
    Core loose;
    loose.SetBackend(&plain);
    loose.Play("a.mp4", TextureOptions(), 0);
    Step(loose, 0);
    plain.status.has_frame = true;
    plain.status.time = 10;
    plain.status.duration = 10;
    plain.status.is_ended = true;
    events = Step(loose, 0.1);
    CHECK(events.size() == 2 && events[1].type == EVENT_ENDED);
    CHECK(plain.seeks.empty());
}

static void TestPrefetchPlan()
{
    std::vector<PrefetchItem> items;
    PrefetchItem item;

    item.url = "a";
    item.size = 10;
    items.push_back(item);
    item.url = "b";
    item.size = 0;          // no size: skipped
    items.push_back(item);
    item.url = "c";
    item.size = 25;         // does not fit after a
    items.push_back(item);
    item.url = "d";
    item.size = 20;         // fits in what is left
    items.push_back(item);
    item.url = "a";
    item.size = 1;          // already taken
    items.push_back(item);
    item.url = "";
    item.size = 1;
    items.push_back(item);
    item.url = "e";
    item.size = 1;          // budget is spent: 10 + 20 = 30
    items.push_back(item);

    std::vector<std::string> urls = PlanPrefetch(items, 30);
    CHECK(urls.size() == 2);
    CHECK(urls.size() == 2 && urls[0] == "a" && urls[1] == "d");

    CHECK(PlanPrefetch(items, 0).empty());
    CHECK(PlanPrefetch(std::vector<PrefetchItem>(), 100).empty());

    urls = PlanPrefetch(items, 1000);
    CHECK(urls.size() == 4);

    FakeBackend android(MODE_OVERLAY);
    android.cached.push_back("a");
    Core core;
    core.SetBackend(&android);
    core.Prefetch(items, 30, true);
    CHECK(android.prefetched.size() == 2);
    CHECK(android.unmetered_only);
    // The sizes in Lua are promises: the backend gets the budget to hold the real files to it
    CHECK(Near(android.budget, 30));
    CHECK(core.IsCached("a"));
    CHECK(!core.IsCached("d"));
    CHECK(!core.IsCached(""));

    // An empty list still reaches the backend: it deletes what is not wanted
    core.Prefetch(std::vector<PrefetchItem>(), 30, false);
    CHECK(android.prefetched.empty());
    CHECK(!android.unmetered_only);
}

static void TestStub()
{
    StubBackend stub;
    Core core;
    core.SetBackend(&stub);
    CHECK(core.GetMode() == MODE_STUB);
    CHECK(!core.IsCached("a.mp4"));

    Options options;
    options.duration = 2;
    options.muted = true;
    CHECK(core.Play("a.mp4", options, 0) != 0);
    CHECK(Step(core, 0).empty());

    std::vector<Event> events = Step(core, 0.016);
    CHECK(events.size() == 1 && events[0].type == EVENT_STARTED);
    CHECK(events[0].width == 0 && Near(events[0].duration, 2));

    State state;
    double now = 0.016;
    bool ended = false;

    while (!ended && now < 10)
    {
        now += 0.1;
        events = Step(core, now);
        ended = !events.empty() && events[0].type == EVENT_ENDED;
    }

    CHECK(ended);
    CHECK(now > 2.0 && now < 2.25);
    CHECK(core.GetState(&state) && state.is_ended && state.is_muted && Near(state.time, 2));
    core.Close();

    // A paused app stops the stub too
    options.duration = 1;
    core.Play("a.mp4", options, 0);
    Step(core, 0);
    CHECK(Step(core, 0.1).size() == 1);
    CHECK(Step(core, 100).empty());
    CHECK(Step(core, 200).size() == 1);
    core.Close();

    // Zero duration ends right after the start
    options.duration = 0;
    core.Play("a.mp4", options, 0);
    Step(core, 0);
    events = Step(core, 0.1);
    CHECK(events.size() == 2 && events[0].type == EVENT_STARTED && events[1].type == EVENT_ENDED);
}

int main()
{
    TestErrorNames();
    TestPlayRules();
    TestEvents();
    TestErrors();
    TestTimeout();
    TestStall();
    TestStallFromStart();
    TestStrictHeldAtEnd();
    TestStrictEarlyEndOnce();
    TestEndWithoutFrame();
    TestFrozenAfterEnd();
    TestWatch();
    TestStrictSession();
    TestPrefetchPlan();
    TestStub();

    printf("%d checks, %d failed\n", g_Total, g_Failed);
    return g_Failed ? 1 : 0;
}
