package android.view;

import android.content.Context;

public class SurfaceView extends View
{
    private final SurfaceHolder holder = new SurfaceHolder();

    public SurfaceView(Context context) { super(context); }

    public SurfaceHolder getHolder() { return holder; }
    public void setZOrderOnTop(boolean is_on_top) {}
}
