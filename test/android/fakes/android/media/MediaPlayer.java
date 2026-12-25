// The state machine of MediaPlayer without a picture. The test fires the callbacks; calls in a wrong state throw as on a
// device
package android.media;

import android.content.Context;
import android.net.Uri;
import android.view.SurfaceHolder;

import java.io.File;
import java.io.IOException;

public class MediaPlayer
{
    public interface OnPreparedListener { void onPrepared(MediaPlayer mp); }
    public interface OnInfoListener { boolean onInfo(MediaPlayer mp, int what, int extra); }
    public interface OnCompletionListener { void onCompletion(MediaPlayer mp); }
    public interface OnErrorListener { boolean onError(MediaPlayer mp, int what, int extra); }
    public interface OnVideoSizeChangedListener { void onVideoSizeChanged(MediaPlayer mp, int width, int height); }
    public interface OnSeekCompleteListener { void onSeekComplete(MediaPlayer mp); }

    public static final int MEDIA_INFO_VIDEO_RENDERING_START = 3;
    public static final int MEDIA_ERROR_SERVER_DIED = 100;
    public static final int SEEK_CLOSEST = 3;

    public static class TrackInfo
    {
        public static final int MEDIA_TRACK_TYPE_VIDEO = 1;
        public static final int MEDIA_TRACK_TYPE_AUDIO = 2;
        private final int type;

        public TrackInfo(int type) { this.type = type; }
        public int getTrackType() { return type; }
    }

    // The player of the last session
    public static MediaPlayer last;

    public OnPreparedListener on_prepared;
    public OnInfoListener on_info;
    public OnCompletionListener on_completion;
    public OnErrorListener on_error;
    public OnVideoSizeChangedListener on_size;
    public OnSeekCompleteListener on_seek;

    public String source;
    public String state = "idle";
    public int position = 0;
    public int seek_to = -1;
    public int seek_mode = -1;
    public int starts = 0;
    public int prepares = 0;
    public TrackInfo[] tracks = {new TrackInfo(TrackInfo.MEDIA_TRACK_TYPE_VIDEO),
                                 new TrackInfo(TrackInfo.MEDIA_TRACK_TYPE_AUDIO)};

    public MediaPlayer() { last = this; }

    private void need(String states)
    {
        if (!states.contains(state))
            throw new IllegalStateException(state + ", needs " + states);
    }

    public void setOnPreparedListener(OnPreparedListener listener) { on_prepared = listener; }
    public void setOnInfoListener(OnInfoListener listener) { on_info = listener; }
    public void setOnCompletionListener(OnCompletionListener listener) { on_completion = listener; }
    public void setOnErrorListener(OnErrorListener listener) { on_error = listener; }
    public void setOnVideoSizeChangedListener(OnVideoSizeChangedListener listener) { on_size = listener; }
    public void setOnSeekCompleteListener(OnSeekCompleteListener listener) { on_seek = listener; }
    public void setDisplay(SurfaceHolder holder) {}
    public void setScreenOnWhilePlaying(boolean is_on) {}
    public void setVolume(float left, float right) {}

    public void setDataSource(String path) throws IOException
    {
        need("idle");

        if (!new File(path).isFile())
            throw new IOException("no file " + path);

        source = path;
        state = "initialized";
    }

    public void setDataSource(Context context, Uri uri)
    {
        need("idle");
        source = uri.toString();
        state = "initialized";
    }

    public void prepareAsync()
    {
        need("initialized");
        state = "preparing";
        ++prepares;
    }

    public void start()
    {
        need("prepared started completed");
        state = "started";
        ++starts;
    }

    public void seekTo(int ms)
    {
        need("prepared started completed");
        seek_to = ms;
        seek_mode = 0;
    }

    public void seekTo(long ms, int mode)
    {
        seekTo((int)ms);
        seek_mode = mode;
    }

    public void reset()
    {
        need("idle initialized preparing prepared started completed error");
        state = "idle";
        position = 0;
    }

    public void release() { state = "released"; }

    public int getCurrentPosition()
    {
        need("prepared started completed");
        return position;
    }

    public int getDuration()
    {
        need("prepared started completed");
        return 4000;
    }

    public int getVideoWidth() { return 640; }
    public int getVideoHeight() { return 360; }

    public TrackInfo[] getTrackInfo()
    {
        need("prepared started completed");
        return tracks;
    }

    // ---- fired by the test

    public void prepared()
    {
        need("preparing");
        state = "prepared";
        on_size.onVideoSizeChanged(this, 640, 360);
        on_prepared.onPrepared(this);
    }

    public void frame() { on_info.onInfo(this, MEDIA_INFO_VIDEO_RENDERING_START, 0); }
    public void info(int what) { on_info.onInfo(this, what, 0); }

    public void sought()
    {
        position = seek_to;

        if (on_seek != null)
            on_seek.onSeekComplete(this);
    }

    public void completed()
    {
        state = "completed";
        position = 4000;
        on_completion.onCompletion(this);
    }

    public void error(int what, int extra)
    {
        state = "error";
        on_error.onError(this, what, extra);
    }
}
