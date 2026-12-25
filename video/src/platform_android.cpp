// Android backend (SPEC.md, "Android"): the overlay lives in src/java/com/maningame/video/VideoOverlay.java. The engine
// thread calls its methods; it reports back through native methods registered here, from the UI thread. Reports carry
// the token of their video, so the ones of a closed video are dropped.
#if defined(DM_PLATFORM_ANDROID)

#include <dmsdk/sdk.h>
#include <dmsdk/dlib/android.h>
#include <dmsdk/dlib/mutex.h>

#include "platform.h"

namespace video
{

static const char* OVERLAY_CLASS = "com.maningame.video.VideoOverlay";

// Match the ERROR_* kinds of VideoOverlay.java
enum AndroidError
{
    ANDROID_NONE,
    ANDROID_NETWORK,
    ANDROID_DECODE,
    ANDROID_SOURCE,
    ANDROID_PLAYER,
};

static Error ToError(int kind)
{
    switch (kind)
    {
    case ANDROID_NONE: return VIDEO_ERROR_NONE;
    case ANDROID_NETWORK: return VIDEO_ERROR_NETWORK;
    case ANDROID_DECODE: return VIDEO_ERROR_DECODE;
    case ANDROID_SOURCE: return VIDEO_ERROR_SOURCE;
    default: return VIDEO_ERROR_PLAYER;
    }
}

// What the UI thread reported about the video of `token`
struct Report
{
    int token;
    bool is_started;
    bool is_ended;
    int width;
    int height;
    int duration_ms;
    int position_ms;
    int error;
    int code;
};

static dmMutex::HMutex g_Mutex = 0;
static Report g_Report;
// Never starts over: after sys.reboot the UI thread may still report the last video of the old overlay
static int g_LastToken = 0;

static void ResetReport(int token)
{
    g_Report.token = token;
    g_Report.is_started = false;
    g_Report.is_ended = false;
    g_Report.width = 0;
    g_Report.height = 0;
    g_Report.duration_ms = 0;
    g_Report.position_ms = 0;
    g_Report.error = ANDROID_NONE;
    g_Report.code = 0;
}

static bool CheckException(JNIEnv* env, const char* what)
{
    if (!env->ExceptionCheck())
        return false;

    env->ExceptionDescribe();
    env->ExceptionClear();
    dmLogError("video: Java exception in %s", what);
    return true;
}

// ---------------------------------------------------------------------------------------------------------------
// Java -> engine, on the UI thread

static void JNICALL NativeStarted(JNIEnv*, jclass, jint token, jint width, jint height, jint duration_ms)
{
    DM_MUTEX_SCOPED_LOCK(g_Mutex);

    if (g_Report.token != token)
        return;

    g_Report.is_started = true;
    g_Report.width = width;
    g_Report.height = height;
    g_Report.duration_ms = duration_ms;
}

static void JNICALL NativePosition(JNIEnv*, jclass, jint token, jint position_ms)
{
    DM_MUTEX_SCOPED_LOCK(g_Mutex);

    if (g_Report.token == token)
        g_Report.position_ms = position_ms;
}

static void JNICALL NativeEnded(JNIEnv*, jclass, jint token)
{
    DM_MUTEX_SCOPED_LOCK(g_Mutex);

    // The core tells a view from an end without a frame, so the start is not made up here. The first of the end and an
    // error stands
    if (g_Report.token == token && g_Report.error == ANDROID_NONE)
        g_Report.is_ended = true;
}

static void JNICALL NativeError(JNIEnv*, jclass, jint token, jint kind, jint code)
{
    DM_MUTEX_SCOPED_LOCK(g_Mutex);

    if (g_Report.token != token || g_Report.error != ANDROID_NONE || g_Report.is_ended)
        return;

    g_Report.error = kind > 0 ? kind : ANDROID_PLAYER;
    g_Report.code = code;
}

// ---------------------------------------------------------------------------------------------------------------
// Engine -> Java

class AndroidBackend : public Backend
{
public:
    AndroidBackend() : m_Overlay(0), m_Open(false), m_Muted(false)
    {
        m_Methods.open = 0;
        m_Methods.close = 0;
        m_Methods.is_cached = 0;
        m_Methods.prefetch = 0;
        m_Methods.destroy = 0;
    }

    bool Init()
    {
        dmAndroid::ThreadAttacher thread;
        JNIEnv* env = thread.GetEnv();

        if (!env || !thread.GetActivity())
            return false;

        jclass overlay_class = dmAndroid::LoadClass(env, OVERLAY_CLASS);

        if (CheckException(env, "LoadClass") || !overlay_class)
        {
            dmLogError("video: failed to load %s", OVERLAY_CLASS);
            return false;
        }

        // Registered explicitly: the engine library is not loaded by the Java class loader, so names would not resolve
        JNINativeMethod natives[] = {
            {(char*)"nativeStarted", (char*)"(IIII)V", (void*)NativeStarted},
            {(char*)"nativePosition", (char*)"(II)V", (void*)NativePosition},
            {(char*)"nativeEnded", (char*)"(I)V", (void*)NativeEnded},
            {(char*)"nativeError", (char*)"(III)V", (void*)NativeError},
        };

        if (env->RegisterNatives(overlay_class, natives, sizeof(natives) / sizeof(natives[0])) != JNI_OK ||
            CheckException(env, "RegisterNatives"))
        {
            dmLogError("video: failed to register the native methods of %s", OVERLAY_CLASS);
            env->DeleteLocalRef(overlay_class);
            return false;
        }

        jmethodID constructor = env->GetMethodID(overlay_class, "<init>", "(Landroid/app/Activity;)V");
        m_Methods.open = env->GetMethodID(overlay_class, "open", "(ILjava/lang/String;Z)V");
        m_Methods.close = env->GetMethodID(overlay_class, "close", "()V");
        m_Methods.is_cached = env->GetMethodID(overlay_class, "isCached", "(Ljava/lang/String;)Z");
        m_Methods.prefetch = env->GetMethodID(overlay_class, "prefetch", "([Ljava/lang/String;DZ)V");
        m_Methods.destroy = env->GetMethodID(overlay_class, "destroy", "()V");

        if (CheckException(env, "GetMethodID") || !constructor || !m_Methods.open || !m_Methods.close ||
            !m_Methods.is_cached || !m_Methods.prefetch || !m_Methods.destroy)
        {
            dmLogError("video: methods of %s not found", OVERLAY_CLASS);
            env->DeleteLocalRef(overlay_class);
            return false;
        }

        jobject overlay = env->NewObject(overlay_class, constructor, thread.GetActivity()->clazz);
        env->DeleteLocalRef(overlay_class);

        if (CheckException(env, "VideoOverlay()") || !overlay)
        {
            dmLogError("video: failed to create the overlay");
            return false;
        }

        m_Overlay = env->NewGlobalRef(overlay);
        env->DeleteLocalRef(overlay);
        return m_Overlay != 0;
    }

    void Destroy()
    {
        if (!m_Overlay)
            return;

        dmAndroid::ThreadAttacher thread;
        JNIEnv* env = thread.GetEnv();

        if (env)
        {
            env->CallVoidMethod(m_Overlay, m_Methods.destroy);
            CheckException(env, "destroy");
            env->DeleteGlobalRef(m_Overlay);
        }

        m_Overlay = 0;
    }

    Mode GetMode()
    {
        return MODE_OVERLAY;
    }

    bool Open(const std::string& url, const Options& options)
    {
        dmAndroid::ThreadAttacher thread;
        JNIEnv* env = thread.GetEnv();

        if (!env || !m_Overlay)
            return false;

        jstring jurl = env->NewStringUTF(url.c_str());

        if (CheckException(env, "NewStringUTF") || !jurl)
            return false;

        g_LastToken = g_LastToken == 0x7fffffff ? 1 : g_LastToken + 1;

        {
            DM_MUTEX_SCOPED_LOCK(g_Mutex);
            ResetReport(g_LastToken);
        }

        env->CallVoidMethod(m_Overlay, m_Methods.open, (jint)g_LastToken, jurl,
                            (jboolean)(options.muted ? JNI_TRUE : JNI_FALSE));
        env->DeleteLocalRef(jurl);

        if (CheckException(env, "open"))
        {
            DM_MUTEX_SCOPED_LOCK(g_Mutex);
            ResetReport(0);
            return false;
        }

        m_Muted = options.muted;
        m_Open = true;
        return true;
    }

    void Close()
    {
        if (!m_Open)
            return;

        m_Open = false;

        {
            DM_MUTEX_SCOPED_LOCK(g_Mutex);
            ResetReport(0);
        }

        dmAndroid::ThreadAttacher thread;
        JNIEnv* env = thread.GetEnv();

        if (!env || !m_Overlay)
            return;

        env->CallVoidMethod(m_Overlay, m_Methods.close);
        CheckException(env, "close");
    }

    void Poll(double now, Playback* out)
    {
        (void)now;

        if (!m_Open)
            return;

        Report report;

        {
            DM_MUTEX_SCOPED_LOCK(g_Mutex);
            report = g_Report;
        }

        out->has_frame = report.is_started;
        out->is_ended = report.is_ended;
        out->is_muted = m_Muted;
        out->width = report.width;
        out->height = report.height;
        out->duration = report.duration_ms / 1000.0;
        out->error = ToError(report.error);
        out->code = report.code;
        // The UI thread reports the position a few times a second: no JNI call in every frame
        out->time = report.position_ms / 1000.0;
    }

    bool CanSeek()
    {
        return false;
    }

    void Seek(double time)
    {
        (void)time;
    }

    void Prefetch(const std::vector<std::string>& urls, double budget, bool unmetered_only)
    {
        dmAndroid::ThreadAttacher thread;
        JNIEnv* env = thread.GetEnv();

        if (!env || !m_Overlay)
            return;

        jclass string_class = env->FindClass("java/lang/String");

        if (CheckException(env, "FindClass") || !string_class)
            return;

        jobjectArray array = env->NewObjectArray((jsize)urls.size(), string_class, 0);

        if (CheckException(env, "NewObjectArray") || !array)
        {
            env->DeleteLocalRef(string_class);
            return;
        }

        for (size_t i = 0; i < urls.size(); ++i)
        {
            jstring jurl = env->NewStringUTF(urls[i].c_str());

            if (CheckException(env, "NewStringUTF") || !jurl)
            {
                env->DeleteLocalRef(array);
                env->DeleteLocalRef(string_class);
                return;
            }

            env->SetObjectArrayElement(array, (jsize)i, jurl);
            env->DeleteLocalRef(jurl);
        }

        env->CallVoidMethod(m_Overlay, m_Methods.prefetch, array, (jdouble)budget,
                            (jboolean)(unmetered_only ? JNI_TRUE : JNI_FALSE));
        CheckException(env, "prefetch");
        env->DeleteLocalRef(array);
        env->DeleteLocalRef(string_class);
    }

    bool IsCached(const std::string& url)
    {
        dmAndroid::ThreadAttacher thread;
        JNIEnv* env = thread.GetEnv();

        if (!env || !m_Overlay)
            return false;

        jstring jurl = env->NewStringUTF(url.c_str());

        if (CheckException(env, "NewStringUTF") || !jurl)
            return false;

        jboolean cached = env->CallBooleanMethod(m_Overlay, m_Methods.is_cached, jurl);
        env->DeleteLocalRef(jurl);
        return !CheckException(env, "isCached") && cached;
    }

private:
    struct
    {
        jmethodID open;
        jmethodID close;
        jmethodID is_cached;
        jmethodID prefetch;
        jmethodID destroy;
    } m_Methods;

    jobject m_Overlay;
    bool m_Open;
    bool m_Muted;
};

Backend* PlatformCreate(const Settings& settings)
{
    (void)settings;

    if (!g_Mutex)
        g_Mutex = dmMutex::New();

    ResetReport(0);

    AndroidBackend* backend = new AndroidBackend();

    if (!backend->Init())
    {
        dmLogError("video: the Android player failed to start");
        delete backend;
        return 0;
    }

    return backend;
}

void PlatformDestroy(Backend* backend)
{
    if (!backend)
        return;

    AndroidBackend* android = (AndroidBackend*)backend;
    android->Close();
    android->Destroy();
    delete android;
}

} // namespace video

#endif
