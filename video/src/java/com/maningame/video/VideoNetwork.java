// Which network the prefetch may use, and a call when it may go on (SPEC.md, "prefetch")
package com.maningame.video;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;
import android.util.Log;

final class VideoNetwork implements VideoCache.Gate
{
    private static final String TAG = "video";

    private final Context context;
    private ConnectivityManager.NetworkCallback callback;

    // The application context: a download may outlive the activity for a moment
    VideoNetwork(Context context)
    {
        this.context = context;
    }

    private ConnectivityManager manager()
    {
        return (ConnectivityManager)context.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    private static boolean isAllowed(NetworkCapabilities capabilities, boolean unmetered_only)
    {
        return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!unmetered_only || capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
    }

    @Override
    public boolean isAllowed(boolean unmetered_only)
    {
        try
        {
            ConnectivityManager manager = manager();

            if (manager == null)
                return !unmetered_only;

            // The same answer as in the callback below
            if (Build.VERSION.SDK_INT >= 24)
                return isAllowed(manager.getNetworkCapabilities(manager.getActiveNetwork()), unmetered_only);

            NetworkInfo info = manager.getActiveNetworkInfo();

            if (info == null || !info.isConnected())
                return false;

            return !unmetered_only || !manager.isActiveNetworkMetered();
        }
        catch (SecurityException e)
        {
            Log.w(TAG, "no ACCESS_NETWORK_STATE: prefetch only without unmetered_only", e);
            return !unmetered_only;
        }
    }

    // Android 7.0 and newer. On older ones the rest waits for the next prefetch of the game
    @Override
    public synchronized void watch(final boolean unmetered_only, final Runnable allowed)
    {
        unwatch();

        if (Build.VERSION.SDK_INT < 24)
            return;

        ConnectivityManager.NetworkCallback next = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities)
            {
                if (isAllowed(capabilities, unmetered_only))
                    allowed.run();
            }
        };

        try
        {
            manager().registerDefaultNetworkCallback(next);
            callback = next;
        }
        catch (RuntimeException e)
        {
            // No permission or too many callbacks in the app
            Log.w(TAG, "prefetch does not wait for the network", e);
        }
    }

    @Override
    public synchronized void unwatch()
    {
        if (callback == null)
            return;

        try
        {
            manager().unregisterNetworkCallback(callback);
        }
        catch (RuntimeException e)
        {
            Log.w(TAG, "the network callback was already gone", e);
        }

        callback = null;
    }
}
