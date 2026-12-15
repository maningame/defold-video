// Lua API of the extension (SPEC.md, "Lua API"): the module table, options, the callback in the context of the
// script that called play.
#define EXTENSION_NAME Video
#define LIB_NAME "Video"
#define MODULE_NAME "video"

#include <dmsdk/sdk.h>

#include <string>
#include <vector>

#include "core.h"
#include "platform.h"

namespace video
{

struct Binding
{
    lua_State* L;
    dmScript::LuaCallbackInfo* callback;
    int owner;          // registry reference to the script instance that called play
    uint32_t session;

    Binding() : L(0), callback(0), owner(LUA_NOREF), session(0) {}
};

static Settings g_Settings;
static Core g_Core;
static Backend* g_Backend = 0;
static Binding g_Binding;
static std::vector<Binding> g_Retired;
static std::vector<Event> g_Events;
static bool g_Dispatching = false;

static double Now()
{
    return (double)dmTime::GetMonotonicTime() / 1000000.0;
}

static void Free(Binding& binding)
{
    if (binding.callback)
        dmScript::DestroyCallback(binding.callback);

    if (binding.owner != LUA_NOREF)
        dmScript::Unref(binding.L, LUA_REGISTRYINDEX, binding.owner);

    binding = Binding();
}

// A callback may close its own session: the binding it runs in is freed after it returns
static void Retire()
{
    if (!g_Binding.callback)
        return;

    if (g_Dispatching)
        g_Retired.push_back(g_Binding);
    else
        Free(g_Binding);

    g_Binding = Binding();
}

static bool IsOwnerAlive(const Binding& binding)
{
    if (binding.owner == LUA_NOREF)
        return true;

    lua_State* L = binding.L;
    DM_LUA_STACK_CHECK(L, 0);

    dmScript::GetInstance(L);
    lua_rawgeti(L, LUA_REGISTRYINDEX, binding.owner);
    dmScript::SetInstance(L);
    bool alive = dmScript::IsInstanceValid(L);
    dmScript::SetInstance(L);
    return alive;
}

static void SetNumber(lua_State* L, const char* name, double value)
{
    lua_pushnumber(L, value);
    lua_setfield(L, -2, name);
}

static void SetInteger(lua_State* L, const char* name, int value)
{
    lua_pushinteger(L, value);
    lua_setfield(L, -2, name);
}

static void SetBoolean(lua_State* L, const char* name, bool value)
{
    lua_pushboolean(L, value);
    lua_setfield(L, -2, name);
}

static void Call(const Event& event)
{
    dmScript::LuaCallbackInfo* callback = g_Binding.callback;
    lua_State* L = dmScript::GetCallbackLuaContext(callback);
    DM_LUA_STACK_CHECK(L, 0);

    if (!dmScript::SetupCallback(callback))
        return;

    lua_pushinteger(L, event.type);
    lua_newtable(L);

    if (event.type == EVENT_ERROR)
    {
        lua_pushstring(L, ErrorName(event.error));
        lua_setfield(L, -2, "error");
        SetInteger(L, "code", event.code);
    }
    else
    {
        SetNumber(L, "duration", event.duration);

        if (event.type == EVENT_STARTED)
        {
            SetInteger(L, "width", event.width);
            SetInteger(L, "height", event.height);
        }
    }

    dmScript::PCall(L, 3, 0);
    dmScript::TeardownCallback(callback);
}

static void Dispatch()
{
    g_Dispatching = true;

    for (size_t i = 0; i < g_Events.size(); ++i)
    {
        const Event event = g_Events[i];

        // Closed or replaced from an earlier callback of this frame
        if (!g_Binding.callback || g_Binding.session != event.session)
            continue;

        if (!dmScript::IsCallbackValid(g_Binding.callback))
            continue;

        Call(event);

        // An error closes the session in the core: its callback is done
        if (event.type == EVENT_ERROR && g_Binding.session == event.session)
            Retire();
    }

    g_Events.clear();
    g_Dispatching = false;

    for (size_t i = 0; i < g_Retired.size(); ++i)
        Free(g_Retired[i]);

    g_Retired.clear();
}

static void Update()
{
    // The script that started the video is gone: nobody will close it, so the session goes away silently
    if (g_Binding.callback && g_Core.IsActive() && !IsOwnerAlive(g_Binding))
    {
        g_Core.Close();
        Retire();
    }

    g_Core.Update(Now(), &g_Events);

    if (!g_Events.empty())
        Dispatch();
}

static void CloseSession()
{
    g_Core.Close();
    Retire();
}

// ---------------------------------------------------------------------------------------------------------------
// Lua

static bool GetBooleanField(lua_State* L, int index, const char* name, bool fallback)
{
    lua_getfield(L, index, name);
    bool value = lua_isnil(L, -1) ? fallback : lua_toboolean(L, -1) != 0;
    lua_pop(L, 1);
    return value;
}

static double GetNumberField(lua_State* L, int index, const char* name, double fallback)
{
    lua_getfield(L, index, name);
    double value = fallback;

    if (!lua_isnil(L, -1))
    {
        if (!lua_isnumber(L, -1))
        {
            lua_pop(L, 1);
            luaL_error(L, "video: option '%s' must be a number", name);
            return fallback;
        }

        value = lua_tonumber(L, -1);
    }

    lua_pop(L, 1);
    return value;
}

static void ReadOptions(lua_State* L, int index, Options* options)
{
    if (lua_isnoneornil(L, index))
        return;

    luaL_checktype(L, index, LUA_TTABLE);

    lua_getfield(L, index, "texture");

    if (!lua_isnil(L, -1))
    {
        if (!lua_isnumber(L, -1))
        {
            lua_pop(L, 1);
            luaL_error(L, "video: option 'texture' must be the handle from resource.get_texture_info");
            return;
        }

        options->texture = (uint64_t)lua_tonumber(L, -1);
        options->has_texture = options->texture != 0;
    }

    lua_pop(L, 1);

    options->strict = GetBooleanField(L, index, "strict", options->strict);
    options->muted = GetBooleanField(L, index, "muted", options->muted);
    options->start_timeout = GetNumberField(L, index, "start_timeout", options->start_timeout);
    options->stall_timeout = GetNumberField(L, index, "stall_timeout", options->stall_timeout);
    options->duration = GetNumberField(L, index, "duration", options->duration);
}

static int GetModeLua(lua_State* L)
{
    DM_LUA_STACK_CHECK(L, 1);
    lua_pushinteger(L, g_Core.GetMode());
    return 1;
}

static int PlayLua(lua_State* L)
{
    DM_LUA_STACK_CHECK(L, 1);

    const char* url = luaL_checkstring(L, 1);
    Options options;
    ReadOptions(L, 2, &options);
    luaL_checktype(L, 3, LUA_TFUNCTION);

    if (g_Core.IsActive())
    {
        lua_pushboolean(L, 0);
        return 1;
    }

    uint32_t session = g_Core.Play(url, options, Now());

    if (!session)
    {
        lua_pushboolean(L, 0);
        return 1;
    }

    Binding binding;
    binding.L = dmScript::GetMainThread(L);
    binding.callback = dmScript::CreateCallback(L, 3);
    binding.session = session;

    if (!binding.callback)
    {
        g_Core.Close();
        return DM_LUA_ERROR("video.play: the callback needs a script instance, call it from a script");
    }

    dmScript::GetInstance(L);
    binding.owner = dmScript::Ref(L, LUA_REGISTRYINDEX);

    // An error of the last session was dispatched, but its binding may still wait for the end of the frame
    Retire();
    g_Binding = binding;

    lua_pushboolean(L, 1);
    return 1;
}

static int CloseLua(lua_State* L)
{
    DM_LUA_STACK_CHECK(L, 0);
    (void)L;
    CloseSession();
    return 0;
}

static int GetStateLua(lua_State* L)
{
    DM_LUA_STACK_CHECK(L, 1);
    State state;

    if (!g_Core.GetState(&state))
    {
        lua_pushnil(L);
        return 1;
    }

    lua_newtable(L);
    SetInteger(L, "mode", state.mode);
    SetNumber(L, "time", state.time);
    SetNumber(L, "duration", state.duration);
    SetInteger(L, "width", state.width);
    SetInteger(L, "height", state.height);
    SetBoolean(L, "is_started", state.is_started);
    SetBoolean(L, "is_ended", state.is_ended);
    SetBoolean(L, "is_muted", state.is_muted);
    return 1;
}

static int PrefetchLua(lua_State* L)
{
    DM_LUA_STACK_CHECK(L, 0);
    luaL_checktype(L, 1, LUA_TTABLE);

    double budget = 32.0 * 1024 * 1024;
    bool unmetered_only = true;

    if (!lua_isnoneornil(L, 2))
    {
        luaL_checktype(L, 2, LUA_TTABLE);
        budget = GetNumberField(L, 2, "budget", budget);
        unmetered_only = GetBooleanField(L, 2, "unmetered_only", unmetered_only);
    }

    std::vector<PrefetchItem> items;
    int count = (int)lua_objlen(L, 1);

    for (int i = 1; i <= count; ++i)
    {
        lua_rawgeti(L, 1, i);

        if (lua_istable(L, -1))
        {
            PrefetchItem item;

            lua_getfield(L, -1, "url");
            item.url = lua_isstring(L, -1) ? lua_tostring(L, -1) : "";
            lua_pop(L, 1);

            lua_getfield(L, -1, "size");
            item.size = lua_isnumber(L, -1) ? lua_tonumber(L, -1) : 0;
            lua_pop(L, 1);

            items.push_back(item);
        }

        lua_pop(L, 1);
    }

    g_Core.Prefetch(items, budget, unmetered_only);
    return 0;
}

static int IsCachedLua(lua_State* L)
{
    DM_LUA_STACK_CHECK(L, 1);
    const char* url = luaL_checkstring(L, 1);
    lua_pushboolean(L, g_Core.IsCached(url));
    return 1;
}

static const luaL_reg MODULE_METHODS[] = {
    {"get_mode", GetModeLua},
    {"play", PlayLua},
    {"close", CloseLua},
    {"get_state", GetStateLua},
    {"prefetch", PrefetchLua},
    {"is_cached", IsCachedLua},
    {0, 0},
};

static void LuaInit(lua_State* L)
{
    DM_LUA_STACK_CHECK(L, 0);
    luaL_register(L, MODULE_NAME, MODULE_METHODS);

#define SET_CONSTANT(name)        \
    lua_pushinteger(L, name);     \
    lua_setfield(L, -2, #name);

    SET_CONSTANT(MODE_NONE);
    SET_CONSTANT(MODE_TEXTURE);
    SET_CONSTANT(MODE_OVERLAY);
    SET_CONSTANT(MODE_STUB);
    SET_CONSTANT(EVENT_STARTED);
    SET_CONSTANT(EVENT_ENDED);
    SET_CONSTANT(EVENT_ERROR);

#undef SET_CONSTANT

    for (int error = VIDEO_ERROR_TIMEOUT; error < VIDEO_ERROR_COUNT; ++error)
    {
        const char* name = ErrorName((Error)error);
        std::string key = "ERROR_";

        for (const char* c = name; *c; ++c)
            key += (*c >= 'a' && *c <= 'z') ? (char)(*c - 'a' + 'A') : *c;

        lua_pushstring(L, name);
        lua_setfield(L, -2, key.c_str());
    }

    lua_pop(L, 1);
}

} // namespace video

static dmExtension::Result AppInitializeVideo(dmExtension::AppParams* params)
{
    video::g_Settings.stub = dmConfigFile::GetInt(params->m_ConfigFile, "video.stub", 0) != 0;
    video::g_Settings.web_audio = dmConfigFile::GetInt(params->m_ConfigFile, "video.web_audio", 0) != 0;
    video::g_Settings.cors_bypass = dmConfigFile::GetInt(params->m_ConfigFile, "video.cors_bypass", 0) != 0;
    return dmExtension::RESULT_OK;
}

static dmExtension::Result InitializeVideo(dmExtension::Params* params)
{
    video::g_Backend = video::PlatformCreate(video::g_Settings);
    video::g_Core.SetBackend(video::g_Backend);
    video::LuaInit(params->m_L);
    return dmExtension::RESULT_OK;
}

static dmExtension::Result UpdateVideo(dmExtension::Params* params)
{
    (void)params;
    video::Update();
    return dmExtension::RESULT_OK;
}

// Also on sys.reboot: the Lua state goes away with the callback, and the overlay must not outlive the engine
static dmExtension::Result FinalizeVideo(dmExtension::Params* params)
{
    (void)params;
    video::CloseSession();
    video::Free(video::g_Binding);
    video::g_Core.SetBackend(0);
    video::PlatformDestroy(video::g_Backend);
    video::g_Backend = 0;
    return dmExtension::RESULT_OK;
}

static dmExtension::Result AppFinalizeVideo(dmExtension::AppParams* params)
{
    (void)params;
    return dmExtension::RESULT_OK;
}

DM_DECLARE_EXTENSION(EXTENSION_NAME, LIB_NAME, AppInitializeVideo, AppFinalizeVideo, InitializeVideo, UpdateVideo, 0,
                     FinalizeVideo)
