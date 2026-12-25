// Android backend of Video (SPEC.md, "Android"): a window above the game with a SurfaceView fitted inside and a
// MediaPlayer drawing into it. The window is clear until the first frame, then black. It takes no touches: they go
// to the game.
//
// Threads: the engine calls the public methods on its own thread; they post to the UI thread, which owns the player
// and the window. Reports go back through the native methods, which are safe from any thread. Every video has a token
// from the engine: reports carry it, and the engine drops the ones of a video it already closed.
package com.maningame.video;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.PixelCopy;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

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

    // Constants of newer API levels: MediaPlayer sends them by number
    private static final int MEDIA_INFO_VIDEO_NOT_PLAYING = 805;

    private static final int POSITION_PERIOD_MS = 200;
    private static final String CACHE_DIR = "defold-video";
    // Back from the background after the end without a copy of the last frame: the frame this far from it. At the very
    // end there is none, the sound is often a bit longer than the picture
    private static final int LAST_FRAME_MS = 500;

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
        this.cache = new VideoCache(new File(activity.getCacheDir(), CACHE_DIR),
                                    new VideoNetwork(activity.getApplicationContext()));
    }

    // ------------------------------------------------------------------------------------------------------------
    // Engine thread

    public void open(final int token, final String url, final boolean muted)
    {
        final String cached = cache.acquire(url);

        ui.post(new Runnable() {
            @Override
            public void run()
            {
                closeSession();
                session = new Session(token, url, cached, muted);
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

    public void prefetch(String[] urls, double budget, boolean unmetered_only)
    {
        cache.prefetch(urls, budget, unmetered_only);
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
        MediaPlayer.OnVideoSizeChangedListener, MediaPlayer.OnSeekCompleteListener, View.OnLayoutChangeListener
    {
        private final int token;
        private final String url;
        private final boolean muted;
        // The prefetched file while it is played, null when the url itself is
        private String cached;
        private final boolean is_pinned;

        private FrameLayout root;
        private SurfaceView surface;
        private MediaPlayer player;
        private boolean is_attached = false;
        private boolean is_prepared = false;
        private boolean is_seeking = false;
        private boolean is_started = false;
        private boolean is_completed = false;
        private boolean is_failed = false;
        private boolean is_released = false;
        // Where the video was when the surface went away with the app; it continues from there
        private int resume_ms = 0;
        private int video_width = 0;
        private int video_height = 0;
        // The last frame of the ended video lies under the surface: the surface comes back from the background empty
        private boolean has_last_frame = false;

        private final Runnable tick = new Runnable() {
            @Override
            public void run()
            {
                if (is_released || is_completed || is_failed)
                    return;

                if (player != null && is_prepared && !is_seeking)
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

        Session(int token, String url, String cached, boolean muted)
        {
            this.token = token;
            this.url = url;
            this.cached = cached;
            this.is_pinned = cached != null;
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
                // Another file would not help: the window is the problem
                cached = null;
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

            if (is_pinned)
                cache.release(url);
        }

        // An error ends the video: the engine closes the session and removes the window with close(). A video watched to
        // the end stays watched
        private void fail(int kind, int code)
        {
            if (is_failed || is_released || is_completed)
                return;

            if (cached != null)
            {
                // The file goes away, so the next prefetch downloads it again
                Log.w(TAG, "the prefetched file does not play: " + cached);
                cached = null;
                cache.discard(url);

                // Nobody saw it yet: once more from the url, within the same start timeout
                if (!is_started)
                {
                    is_prepared = false;

                    // Without a surface surfaceCreated does it
                    if (surface.getHolder().getSurface().isValid())
                        prepare(surface.getHolder());

                    return;
                }
            }

            is_failed = true;
            nativeError(token, kind, code);
        }

        private boolean hasVideoTrack(MediaPlayer mp)
        {
            try
            {
                MediaPlayer.TrackInfo[] tracks = mp.getTrackInfo();

                for (MediaPlayer.TrackInfo track : tracks)
                {
                    if (track.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO)
                        return true;
                }

                return tracks.length == 0;
            }
            catch (RuntimeException e)
            {
                // The player does not tell: the first frame will
                return true;
            }
        }

        // The plain seekTo of Android 8.0 and newer goes to the key frame before the position. Older ones have only it,
        // and where it goes is up to the device
        private void seek(MediaPlayer mp, int position_ms)
        {
            is_seeking = true;

            if (Build.VERSION.SDK_INT >= 26)
                mp.seekTo(position_ms, MediaPlayer.SEEK_CLOSEST);
            else
                mp.seekTo(position_ms);
        }

        // The player shows a still frame of a seek only now and then, the copy is always there
        private void keepLastFrame()
        {
            if (Build.VERSION.SDK_INT < 24 || surface.getWidth() <= 0 || surface.getHeight() <= 0 ||
                !surface.getHolder().getSurface().isValid())
                return;

            try
            {
                final Bitmap frame = Bitmap.createBitmap(surface.getWidth(), surface.getHeight(), Bitmap.Config.ARGB_8888);

                PixelCopy.request(surface, frame, new PixelCopy.OnPixelCopyFinishedListener() {
                    @Override
                    public void onPixelCopyFinished(int result)
                    {
                        if (is_released || result != PixelCopy.SUCCESS)
                            return;

                        ImageView view = new ImageView(activity);
                        view.setImageBitmap(frame);
                        root.addView(view, new FrameLayout.LayoutParams(frame.getWidth(), frame.getHeight(), Gravity.CENTER));
                        has_last_frame = true;
                    }
                }, ui);
            }
            catch (RuntimeException | OutOfMemoryError e)
            {
                Log.w(TAG, "the last frame was not copied", e);
            }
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
                player.setOnSeekCompleteListener(this);
            }
            else
            {
                player.reset();
            }

            is_prepared = false;
            is_seeking = false;

            try
            {
                player.setDisplay(holder);
                player.setScreenOnWhilePlaying(true);

                if (cached != null)
                    player.setDataSource(cached);
                else if (url.startsWith("/"))
                    player.setDataSource(url);
                else
                    player.setDataSource(activity, Uri.parse(url));

                float volume = muted ? 0.0f : 1.0f;
                player.setVolume(volume, volume);
                player.prepareAsync();
            }
            catch (Exception e)
            {
                // Missing file, a url the player does not take: MediaPlayer itself would never report anything
                Log.e(TAG, "the video source was not accepted: " + (cached != null ? cached : url), e);
                fail(ERROR_SOURCE, 0);
            }
        }

        @Override
        public void surfaceCreated(SurfaceHolder holder)
        {
            if (is_released || is_failed || has_last_frame)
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

            // A seek on its way to the last position keeps it
            if (is_prepared && is_started && !is_seeking && !is_completed)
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
            is_seeking = false;
        }

        @Override
        public void onPrepared(MediaPlayer mp)
        {
            if (is_released || is_failed || mp != player)
                return;

            is_prepared = true;

            // A sound file would play to its end under the loading screen of the game
            if (!hasVideoTrack(mp))
            {
                fail(ERROR_SOURCE, 0);
                return;
            }

            try
            {
                // After the end the window keeps the last frame: back from the background it shows it again, still
                if (is_completed)
                    seek(mp, Math.max(0, mp.getDuration() - LAST_FRAME_MS));
                else if (resume_ms > 0)
                    seek(mp, resume_ms);
                else
                    mp.start();
            }
            catch (IllegalStateException e)
            {
                Log.e(TAG, "the video did not start", e);
                fail(ERROR_PLAYER, 0);
            }
        }

        // Started earlier, the player would show frames from before the position
        @Override
        public void onSeekComplete(MediaPlayer mp)
        {
            if (is_released || is_failed || mp != player || !is_prepared || !is_seeking)
                return;

            is_seeking = false;

            if (is_completed)
                return;

            try
            {
                mp.start();
            }
            catch (IllegalStateException e)
            {
                Log.e(TAG, "the video did not continue", e);
                fail(ERROR_PLAYER, 0);
            }
        }

        @Override
        public boolean onInfo(MediaPlayer mp, int what, int extra)
        {
            if (is_released || is_failed || mp != player || !is_prepared)
                return false;

            // The decoder of the picture gave up, the sound goes on to the end: nobody watches that
            if (what == MEDIA_INFO_VIDEO_NOT_PLAYING)
            {
                Log.e(TAG, "MediaPlayer plays the sound without the picture");
                fail(ERROR_DECODE, what);
                return false;
            }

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
            if (is_released || is_failed || mp != player || !is_prepared || is_completed)
                return;

            // MediaPlayer reports the first frame before the end, however short the video is: without it there was none
            if (!is_started)
            {
                Log.e(TAG, "the video ended without a frame");
                fail(ERROR_DECODE, 0);
                return;
            }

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
            keepLastFrame();
        }

        // true keeps MediaPlayer from reporting the failed video as completed, which would look like a watched one
        @Override
        public boolean onError(MediaPlayer mp, int what, int extra)
        {
            if (is_released || mp != player)
                return true;

            Log.e(TAG, "MediaPlayer error what=" + what + " extra=" + extra);

            // The media service of the device went down: the file is not to blame, and this player is of no use
            if (what == MediaPlayer.MEDIA_ERROR_SERVER_DIED)
                cached = null;

            fail(errorKind(what, extra), extra != 0 ? extra : what);
            return true;
        }

        @Override
        public void onVideoSizeChanged(MediaPlayer mp, int width, int height)
        {
            if (is_released || mp != player || width <= 0 || height <= 0)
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
