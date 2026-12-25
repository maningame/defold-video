package android.view;

import android.graphics.Bitmap;
import android.os.Handler;

public final class PixelCopy
{
    public static final int SUCCESS = 0;
    public static int result = SUCCESS;

    public interface OnPixelCopyFinishedListener { void onPixelCopyFinished(int result); }

    public static void request(SurfaceView view, Bitmap out, OnPixelCopyFinishedListener listener, Handler handler)
    {
        final int answer = result;
        handler.post(() -> listener.onPixelCopyFinished(answer));
    }
}
