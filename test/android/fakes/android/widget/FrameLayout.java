package android.widget;

import android.content.Context;
import android.view.View;

public class FrameLayout extends View
{
    public static class LayoutParams
    {
        public int width;
        public int height;
        public int gravity;

        public LayoutParams(int width, int height, int gravity)
        {
            this.width = width;
            this.height = height;
            this.gravity = gravity;
        }
    }

    // The first child, and how many there are
    public View child;
    public int count = 0;

    public FrameLayout(Context context) { super(context); }

    public void addView(View view, LayoutParams params)
    {
        if (count++ == 0)
            child = view;

        view.setLayoutParams(params);
    }
}
