package android.util;

public final class Log
{
    public static boolean is_quiet = true;

    private static int print(String tag, String text, Throwable e)
    {
        if (!is_quiet)
            System.out.println("  log: " + tag + ": " + text + (e == null ? "" : " " + e));

        return 0;
    }

    public static int e(String tag, String text) { return print(tag, text, null); }
    public static int e(String tag, String text, Throwable e) { return print(tag, text, e); }
    public static int w(String tag, String text) { return print(tag, text, null); }
    public static int w(String tag, String text, Throwable e) { return print(tag, text, e); }
}
