// Android backend of Video (SPEC.md, "Android"): a window above the game with a SurfaceView fitted inside and a
// MediaPlayer drawing into it. The window is clear until the first frame, then black. It takes no touches: they go
// to the game.
//
// Threads: the engine calls the public methods on its own thread; they post to the UI thread, which owns the player
// and the window. Reports go back through the native methods, which are safe from any thread. Every video has a token
// from the engine: reports carry it, and the engine drops the ones of a video it already closed.
package com.maningame.video;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.io.File;

public final class VideoOverlay
{
    private static final String TAG = "video";

    // Match AndroidError in platform_android.cpp
    static final int ERROR_NETWORK = 1;
    static final int ERROR_DECODE = 2;
    static final int ERROR_SOURCE = 3;
    static final int ERROR_PLAYER = 4;

    // Error codes of MediaPlayer that are not public constants on every API level
    private static final int MEDIA_ERROR_IO = -1004;
    private static final int MEDIA_ERROR_MALFORMED = -1007;
    private static final int MEDIA_ERROR_UNSUPPORTED = -1010;
    private static final int MEDIA_ERROR_TIMED_OUT = -110;

    private static final int POSITION_PERIOD_MS = 200;

    private static native void nativeStarted(int token, int width, int height, int duration_ms);
    private static native void nativePosition(int token, int position_ms);
    private static native void nativeEnded(int token);
    private static native void nativeError(int token, int kind, int code);

    private final Activity activity;
    private final Handler ui;
    private final VideoCache cache;

    // UI thread only
    private Session session;

    public VideoOverlay(Activity activity)
    {
        this.activity = activity;
        this.ui = new Handler(Looper.getMainLooper());
        this.cache = new VideoCache(activity);
    }

    // ------------------------------------------------------------------------------------------------------------
    // Engine thread

    public void open(final int token, final String url, final boolean muted)
    {
        final String source = cache.sourceFor(url);

        ui.post(new Runnable() {
            @Override
            public void run()
            {
                closeSession();
                session = new Session(token, source, muted);
                session.show();
            }
        });
    }

    public void close()
    {
        ui.post(new Runnable() {
            @Override
            public void run()
            {
                closeSession();
            }
        });
    }

    public boolean isCached(String url)
    {
        return cache.isComplete(url);
    }

    public void prefetch(String[] urls, boolean unmetered_only)
    {
        cache.prefetch(urls, unmetered_only);
    }

    public void destroy()
    {
        close();
        cache.shutdown();
    }

    // ------------------------------------------------------------------------------------------------------------
    // UI thread

    private void closeSession()
    {
        if (session == null)
            return;

        session.release();
        session = null;
    }

    private static int errorKind(int what, int extra)
    {
        if (extra == MEDIA_ERROR_IO || extra == MEDIA_ERROR_TIMED_OUT)
            return ERROR_NETWORK;

        if (extra == MEDIA_ERROR_MALFORMED || extra == MEDIA_ERROR_UNSUPPORTED)
            return ERROR_DECODE;

        return ERROR_PLAYER;
    }

    private final class Session implements SurfaceHolder.Callback, MediaPlayer.OnPreparedListener,
        MediaPlayer.OnInfoListener, MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener,
        MediaPlayer.OnVideoSizeChangedListener, View.OnLayoutChangeListener
    {
        private final int token;
        private final String source;
        private final boolean muted;

        private FrameLayout root;
        private SurfaceView surface;
        private MediaPlayer player;
        private boolean is_attached = false;
        private boolean is_prepared = false;
        private boolean is_started = false;
        private boolean is_completed = false;
        private boolean is_failed = false;
        private boolean is_released = false;
        // Where the video was when the surface went away with the app; it continues from there
        private int resume_ms = 0;
        private int video_width = 0;
        private int video_height = 0;

        private final Runnable tick = new Runnable() {
            @Override
            public void run()
            {
                if (is_released)
                    return;

                if (player != null && is_prepared)
                {
                    try
                    {
                        nativePosition(token, player.getCurrentPosition());
                    }
                    catch (IllegalStateException e)
                    {
                        // between reset and prepare
                    }
                }

                ui.postDelayed(this, POSITION_PERIOD_MS);
            }
        };

        Session(int token, String source, boolean muted)
        {
            this.token = token;
            this.source = source;
            this.muted = muted;
        }

        void show()
        {
            // Clear until the first frame: the loading screen of the game stays visible
            root = new FrameLayout(activity);
            root.setBackgroundColor(Color.TRANSPARENT);
            root.addOnLayoutChangeListener(this);
            root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN |
                                       View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                                       View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                                       View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);

            surface = new SurfaceView(activity);
            // Above its own window: the black background of the window must not cover the video
            surface.setZOrderOnTop(true);
            surface.getHolder().setFormat(PixelFormat.TRANSLUCENT);
            surface.getHolder().addCallback(this);
            root.addView(surface, new FrameLayout.LayoutParams(1, 1, Gravity.CENTER));

            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE |
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.CENTER;

            if (Build.VERSION.SDK_INT >= 28)
                params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;

            try
            {
                activity.getWindowManager().addView(root, params);
                is_attached = true;
            }
            catch (RuntimeException e)
            {
                Log.e(TAG, "the video window was not added", e);
                fail(ERROR_PLAYER, 0);
                return;
            }

            ui.post(tick);
        }

        void release()
        {
            if (is_released)
                return;

            is_released = true;
            ui.removeCallbacks(tick);

            if (player != null)
            {
                player.release();
                player = null;
            }

            if (is_attached)
            {
                try
                {
                    activity.getWindowManager().removeViewImmediate(root);
                }
                catch (RuntimeException e)
                {
                    Log.w(TAG, "the video window was already gone", e);
                }

                is_attached = false;
            }
        }

        // An error ends the video: the engine closes the session and removes the window with close()
        private void fail(int kind, int code)
        {
            if (is_failed || is_released)
                return;

            is_failed = true;
            nativeError(token, kind, code);
        }

        // Fit inside the window by the aspect of the video
        private void layoutSurface()
        {
            if (root == null || surface == null)
                return;

            int width = root.getWidth();
            int height = root.getHeight();

            if (width <= 0 || height <= 0 || video_width <= 0 || video_height <= 0)
                return;

            float scale = Math.min((float)width / video_width, (float)height / video_height);
            int fit_width = Math.max(1, Math.round(video_width * scale));
            int fit_height = Math.max(1, Math.round(video_height * scale));
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams)surface.getLayoutParams();

            if (params.width == fit_width && params.height == fit_height)
                return;

            params.width = fit_width;
            params.height = fit_height;
            params.gravity = Gravity.CENTER;
            surface.setLayoutParams(params);
        }

        private void prepare(SurfaceHolder holder)
        {
            if (player == null)
            {
                player = new MediaPlayer();
                player.setOnPreparedListener(this);
                player.setOnInfoListener(this);
                player.setOnCompletionListener(this);
                player.setOnErrorListener(this);
                player.setOnVideoSizeChangedListener(this);
            }
            else
            {
                player.reset();
            }

            is_prepared = false;

            try
            {
                player.setDisplay(holder);
                player.setScreenOnWhilePlaying(true);

                if (source.startsWith("/"))
                    player.setDataSource(source);
                else
                    player.setDataSource(activity, Uri.parse(source));

                float volume = muted ? 0.0f : 1.0f;
                player.setVolume(volume, volume);
                player.prepareAsync();
            }
            catch (Exception e)
            {
                // Missing file, a url the player does not take: MediaPlayer itself would never report anything
                Log.e(TAG, "the video source was not accepted: " + source, e);
                fail(ERROR_SOURCE, 0);
            }
        }

        @Override
        public void surfaceCreated(SurfaceHolder holder)
        {
            if (is_released || is_failed)
                return;

            prepare(holder);
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height)
        {
        }

        // The app went to the background: the player gives up the surface and continues later from here
        @Override
        public void surfaceDestroyed(SurfaceHolder holder)
        {
            if (player == null || is_released)
                return;

            if (is_prepared)
            {
                try
                {
                    resume_ms = player.getCurrentPosition();
                }
                catch (IllegalStateException e)
                {
                    // keeps the last known position
                }
            }

            player.reset();
            is_prepared = false;
        }

        @Override
        public void onPrepared(MediaPlayer mp)
        {
            if (is_released || mp != player)
                return;

            is_prepared = true;

            if (resume_ms > 0)
                mp.seekTo(resume_ms);

            // After the end the window keeps the last frame: back from the background it shows it again, still
            if (!is_completed)
                mp.start();
        }

        @Override
        public boolean onInfo(MediaPlayer mp, int what, int extra)
        {
            if (is_released || mp != player)
                return false;

            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && !is_started)
            {
                is_started = true;
                root.setBackgroundColor(Color.BLACK);
                nativeStarted(token, mp.getVideoWidth(), mp.getVideoHeight(), Math.max(0, mp.getDuration()));
            }

            return false;
        }

        @Override
        public void onCompletion(MediaPlayer mp)
        {
            if (is_released || is_failed || mp != player || is_completed)
                return;

            is_completed = true;

            try
            {
                nativePosition(token, mp.getDuration());
            }
            catch (IllegalStateException e)
            {
                // the position stays as it was
            }

            nativeEnded(token);
        }

        // true keeps MediaPlayer from reporting the failed video as completed, which would look like a watched one
        @Override
        public boolean onError(MediaPlayer mp, int what, int extra)
        {
            if (is_released || mp != player)
                return true;

            Log.e(TAG, "MediaPlayer error what=" + what + " extra=" + extra);
            fail(errorKind(what, extra), extra != 0 ? extra : what);
            return true;
        }

        @Override
        public void onVideoSizeChanged(MediaPlayer mp, int width, int height)
        {
            if (width <= 0 || height <= 0)
                return;

            video_width = width;
            video_height = height;
            layoutSurface();
        }

        @Override
        public void onLayoutChange(View view, int left, int top, int right, int bottom, int old_left, int old_top,
                                   int old_right, int old_bottom)
        {
            layoutSurface();
        }
    }
}
