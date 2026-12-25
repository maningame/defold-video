// One network: none, metered or not. Like on a device, a new callback hears about the network at once
package android.net;

import java.util.ArrayList;
import java.util.List;

public class ConnectivityManager
{
    public static class NetworkCallback
    {
        public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {}
    }

    public final List<NetworkCallback> callbacks = new ArrayList<NetworkCallback>();
    private NetworkCapabilities current;

    // null: no network
    public synchronized void set(Boolean is_metered)
    {
        current = null;

        if (is_metered == null)
            return;

        current = new NetworkCapabilities();
        current.is_metered = is_metered;

        for (NetworkCallback callback : new ArrayList<NetworkCallback>(callbacks))
            callback.onCapabilitiesChanged(new Network(), current);
    }

    public synchronized Network getActiveNetwork() { return current == null ? null : new Network(); }
    public synchronized NetworkCapabilities getNetworkCapabilities(Network network) { return network == null ? null : current; }
    public synchronized NetworkInfo getActiveNetworkInfo() { return current == null ? null : new NetworkInfo(); }
    public synchronized boolean isActiveNetworkMetered() { return current == null || current.is_metered; }

    public synchronized void registerDefaultNetworkCallback(NetworkCallback callback)
    {
        callbacks.add(callback);

        if (current != null)
            callback.onCapabilitiesChanged(new Network(), current);
    }

    public synchronized void unregisterNetworkCallback(NetworkCallback callback)
    {
        if (!callbacks.remove(callback))
            throw new IllegalArgumentException("not registered");
    }
}
