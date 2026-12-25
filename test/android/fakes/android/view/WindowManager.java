package android.view;

import android.widget.FrameLayout;

public class WindowManager
{
    public static class LayoutParams
    {
        public static final int MATCH_PARENT = -1;
        public static final int TYPE_APPLICATION = 2;
        public static final int FLAG_NOT_TOUCHABLE = 0x10;
        public static final int FLAG_NOT_FOCUSABLE = 8;
        public static final int FLAG_LAYOUT_IN_SCREEN = 0x100;
        public static final int FLAG_FULLSCREEN = 0x400;
        public static final int LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES = 1;
        public int gravity;
        public int layoutInDisplayCutoutMode;

        public LayoutParams(int width, int height, int type, int flags, int format) {}
    }

    public boolean is_refusing;
    public FrameLayout root;

    public void addView(View view, LayoutParams params)
    {
        if (is_refusing)
            throw new RuntimeException("bad token");

        root = (FrameLayout)view;
    }

    public void removeViewImmediate(View view) { root = null; }
}
