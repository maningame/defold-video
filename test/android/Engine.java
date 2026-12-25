import android.app.Activity;

// engine.cpp
final class Engine
{
    static native boolean create(Activity activity);
    static native void destroy();
    static native boolean play(String url, double start_timeout, double stall_timeout, double now);
    static native void close();
    static native String update(double now);
    static native double time();
    static native void prefetch(String[] urls, double size, double budget, boolean unmetered_only);
    static native boolean isCached(String url);
}
