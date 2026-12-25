package android.content;

import java.io.File;

public class Context
{
    public static final String CONNECTIVITY_SERVICE = "connectivity";
    public File cache_dir;
    public Object connectivity;

    public File getCacheDir() { return cache_dir; }
    public Context getApplicationContext() { return this; }
    public Object getSystemService(String name) { return connectivity; }
}
