package android.view;

public class SurfaceHolder
{
    public interface Callback
    {
        void surfaceCreated(SurfaceHolder holder);
        void surfaceChanged(SurfaceHolder holder, int format, int width, int height);
        void surfaceDestroyed(SurfaceHolder holder);
    }

    private final Surface surface = new Surface();
    private Callback callback;

    public void setFormat(int format) {}
    public void addCallback(Callback callback) { this.callback = callback; }
    public Surface getSurface() { return surface; }

    public void create()
    {
        surface.is_valid = true;
        callback.surfaceCreated(this);
    }

    public void destroy()
    {
        callback.surfaceDestroyed(this);
        surface.is_valid = false;
    }
}
