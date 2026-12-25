package android.view;

import android.content.Context;

public class View
{
    public static final int SYSTEM_UI_FLAG_IMMERSIVE_STICKY = 0x1000;
    public static final int SYSTEM_UI_FLAG_FULLSCREEN = 4;
    public static final int SYSTEM_UI_FLAG_HIDE_NAVIGATION = 2;
    public static final int SYSTEM_UI_FLAG_LAYOUT_STABLE = 0x100;
    public static final int SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION = 0x200;
    public static final int SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN = 0x400;

    public interface OnLayoutChangeListener
    {
        void onLayoutChange(View view, int left, int top, int right, int bottom, int old_left, int old_top,
                            int old_right, int old_bottom);
    }

    public int background;
    private Object params;

    public View(Context context) {}

    public void setBackgroundColor(int color) { background = color; }
    public void addOnLayoutChangeListener(OnLayoutChangeListener listener) {}
    public void setSystemUiVisibility(int flags) {}
    public int getWidth() { return 1920; }
    public int getHeight() { return 1080; }
    public Object getLayoutParams() { return params; }
    public void setLayoutParams(Object params) { this.params = params; }
}
