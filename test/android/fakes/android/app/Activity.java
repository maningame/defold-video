package android.app;

import android.content.Context;
import android.view.WindowManager;

public class Activity extends Context
{
    public final WindowManager windows = new WindowManager();

    public WindowManager getWindowManager() { return windows; }
}
