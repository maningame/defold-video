// Platform backends (SPEC.md, "Web", "Android"): one of platform_*.cpp is compiled in, the others are empty.
#pragma once

#include "core.h"

namespace video
{

struct Settings
{
    bool stub;          // [video] stub
    bool cors_bypass;   // [video] cors_bypass
    bool web_audio;

    Settings() : stub(false), cors_bypass(false), web_audio(false) {}
};

// Null when nothing plays on this platform (MODE_NONE)
Backend* PlatformCreate(const Settings& settings);
void PlatformDestroy(Backend* backend);

} // namespace video
