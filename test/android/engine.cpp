// The engine side for the Android tests: the real core and the real JNI backend, driven from Java with a clock of the
// test. Events come back as text.
#include <jni.h>
#include <stdio.h>

#include "../../video/src/platform.h"
#include "shim/dmsdk/dlib/android.h"

namespace dmAndroid
{
JavaVM* g_Vm = 0;
ANativeActivity g_Activity = {0};
} // namespace dmAndroid

static video::Core g_Core;
static video::Backend* g_Backend = 0;

static std::string ToString(JNIEnv* env, jstring text)
{
    const char* chars = env->GetStringUTFChars(text, 0);
    std::string out = chars;
    env->ReleaseStringUTFChars(text, chars);
    return out;
}

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*)
{
    dmAndroid::g_Vm = vm;
    return JNI_VERSION_1_6;
}

JNIEXPORT jboolean JNICALL Java_Engine_create(JNIEnv* env, jclass, jobject activity)
{
    dmAndroid::g_Activity.clazz = env->NewGlobalRef(activity);
    g_Backend = video::PlatformCreate(video::Settings());
    g_Core.SetBackend(g_Backend);
    return g_Backend != 0;
}

JNIEXPORT void JNICALL Java_Engine_destroy(JNIEnv* env, jclass)
{
    g_Core.SetBackend(0);
    video::PlatformDestroy(g_Backend);
    g_Backend = 0;
    env->DeleteGlobalRef(dmAndroid::g_Activity.clazz);
}

JNIEXPORT jboolean JNICALL Java_Engine_play(JNIEnv* env, jclass, jstring url, jdouble start, jdouble stall, jdouble now)
{
    video::Options options;
    options.start_timeout = start;
    options.stall_timeout = stall;
    options.strict = true;
    return g_Core.Play(ToString(env, url), options, now) != 0;
}

JNIEXPORT void JNICALL Java_Engine_close(JNIEnv*, jclass)
{
    g_Core.Close();
}

JNIEXPORT jstring JNICALL Java_Engine_update(JNIEnv* env, jclass, jdouble now)
{
    std::vector<video::Event> events;
    g_Core.Update(now, &events);
    std::string out;

    for (size_t i = 0; i < events.size(); ++i)
    {
        const video::Event& event = events[i];
        char text[128];

        if (event.type == video::EVENT_STARTED)
            snprintf(text, sizeof(text), "started %dx%d;", event.width, event.height);
        else if (event.type == video::EVENT_ENDED)
            snprintf(text, sizeof(text), "ended;");
        else
            snprintf(text, sizeof(text), "error %s;", video::ErrorName(event.error));

        out += text;
    }

    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jdouble JNICALL Java_Engine_time(JNIEnv*, jclass)
{
    video::State state;
    return g_Core.GetState(&state) ? state.time : -1;
}

JNIEXPORT void JNICALL Java_Engine_prefetch(JNIEnv* env, jclass, jobjectArray urls, jdouble size, jdouble budget,
                                           jboolean unmetered_only)
{
    std::vector<video::PrefetchItem> items;

    for (jsize i = 0; i < env->GetArrayLength(urls); ++i)
    {
        jstring url = (jstring)env->GetObjectArrayElement(urls, i);
        video::PrefetchItem item;
        item.url = ToString(env, url);
        item.size = size;
        items.push_back(item);
        env->DeleteLocalRef(url);
    }

    g_Core.Prefetch(items, budget, unmetered_only);
}

JNIEXPORT jboolean JNICALL Java_Engine_isCached(JNIEnv* env, jclass, jstring url)
{
    return g_Core.IsCached(ToString(env, url));
}

} // extern "C"
