// Platforms without a player of their own (SPEC.md, "Mode"): the stub on desktops when [video] stub is on, else
// nothing. iOS is here too until it gets a player: the stub must never credit a view on a phone.
#if !defined(DM_PLATFORM_ANDROID) && !defined(DM_PLATFORM_HTML5)

#include "platform.h"

namespace video
{

Backend* PlatformCreate(const Settings& settings)
{
#if defined(DM_PLATFORM_WINDOWS) || defined(DM_PLATFORM_OSX) || defined(DM_PLATFORM_LINUX)
    if (settings.stub)
        return new StubBackend();
#else
    (void)settings;
#endif

    return 0;
}

void PlatformDestroy(Backend* backend)
{
    delete backend;
}

} // namespace video

#endif
