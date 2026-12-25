package android.graphics;

public final class Bitmap
{
    public enum Config { ARGB_8888 }

    private int width;
    private int height;

    public static Bitmap createBitmap(int width, int height, Config config)
    {
        Bitmap bitmap = new Bitmap();
        bitmap.width = width;
        bitmap.height = height;
        return bitmap;
    }

    public int getWidth() { return width; }
    public int getHeight() { return height; }
}
