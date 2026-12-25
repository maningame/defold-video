package android.net;

public final class Uri
{
    private String text;

    public static Uri parse(String text)
    {
        Uri uri = new Uri();
        uri.text = text;
        return uri;
    }

    @Override
    public String toString() { return text; }
}
