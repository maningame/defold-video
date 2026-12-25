package android.net;

public class NetworkCapabilities
{
    public static final int NET_CAPABILITY_NOT_METERED = 11;
    public static final int NET_CAPABILITY_INTERNET = 12;
    public boolean is_metered;

    public boolean hasCapability(int capability)
    {
        return capability == NET_CAPABILITY_INTERNET || (capability == NET_CAPABILITY_NOT_METERED && !is_metered);
    }
}
