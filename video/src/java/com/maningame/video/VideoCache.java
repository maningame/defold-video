// Prefetched videos on Android (SPEC.md, "prefetch"): one file per url in <cacheDir>/defold-video, named by the SHA-1
// of the url. A file is downloaded into <name>.part and renamed when complete, so a file with the final name is always
// whole. Every prefetch deletes the files that are not in its list, then downloads the missing ones one at a time.
package com.maningame.video;

import android.app.Activity;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

final class VideoCache
{
    private static final String TAG = "video";
    private static final String DIR = "defold-video";
    private static final String EXTENSION = ".mp4";
    private static final String PART = ".part";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;

    private final Activity activity;
    private final File dir;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    // A newer prefetch makes the older one stop before its next download
    private final AtomicInteger generation = new AtomicInteger();

    VideoCache(Activity activity)
    {
        this.activity = activity;
        this.dir = new File(activity.getCacheDir(), DIR);
    }

    private static String keyOf(String url)
    {
        try
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest(url.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(hash.length * 2);

            for (byte b : hash)
                out.append(String.format("%02x", b & 0xff));

            return out.toString();
        }
        catch (Exception e)
        {
            return Integer.toHexString(url.hashCode());
        }
    }

    private File fileOf(String url)
    {
        return new File(dir, keyOf(url) + EXTENSION);
    }

    boolean isComplete(String url)
    {
        if (url == null || url.isEmpty())
            return false;

        File file = fileOf(url);
        return file.isFile() && file.length() > 0;
    }

    // The complete file when there is one, else the url itself
    String sourceFor(String url)
    {
        if (isComplete(url))
            return fileOf(url).getAbsolutePath();

        return url;
    }

    void prefetch(final String[] urls, final boolean unmetered_only)
    {
        final int mine = generation.incrementAndGet();

        worker.execute(new Runnable() {
            @Override
            public void run()
            {
                if (mine != generation.get())
                    return;

                removeOthers(urls);

                if (!isNetworkAllowed(unmetered_only))
                    return;

                for (String url : urls)
                {
                    if (mine != generation.get())
                        return;

                    if (!isComplete(url))
                        download(url);
                }
            }
        });
    }

    void shutdown()
    {
        generation.incrementAndGet();
        worker.shutdownNow();
    }

    // Space on the device is freed on any network
    private void removeOthers(String[] urls)
    {
        File[] files = dir.listFiles();

        if (files == null)
            return;

        Set<String> keep = new HashSet<String>();

        for (String url : urls)
            keep.add(keyOf(url));

        for (File file : files)
        {
            String name = file.getName();
            int dot = name.indexOf('.');
            String key = dot < 0 ? name : name.substring(0, dot);

            if (!keep.contains(key) || name.endsWith(PART))
            {
                if (!file.delete())
                    Log.w(TAG, "a cached video was not deleted: " + name);
            }
        }
    }

    private boolean isNetworkAllowed(boolean unmetered_only)
    {
        try
        {
            ConnectivityManager manager =
                (ConnectivityManager)activity.getSystemService(Context.CONNECTIVITY_SERVICE);

            if (manager == null)
                return !unmetered_only;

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

    private void download(String url)
    {
        if (!dir.isDirectory() && !dir.mkdirs())
        {
            Log.w(TAG, "the cache folder was not created");
            return;
        }

        String key = keyOf(url);
        File part = new File(dir, key + PART);
        File done = new File(dir, key + EXTENSION);
        HttpURLConnection connection = null;
        boolean ok = false;

        try
        {
            connection = (HttpURLConnection)new URL(url).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(true);

            int status = connection.getResponseCode();

            if (status != HttpURLConnection.HTTP_OK)
            {
                Log.w(TAG, "prefetch got HTTP " + status + " for " + url);
                return;
            }

            InputStream in = connection.getInputStream();
            OutputStream out = new FileOutputStream(part);
            byte[] buffer = new byte[64 * 1024];
            long total = 0;

            try
            {
                int read;

                while ((read = in.read(buffer)) != -1)
                {
                    out.write(buffer, 0, read);
                    total += read;
                }
            }
            finally
            {
                out.close();
                in.close();
            }

            long expected = connection.getContentLength();
            ok = total > 0 && (expected < 0 || expected == total) && part.renameTo(done);
        }
        catch (Exception e)
        {
            Log.w(TAG, "prefetch failed for " + url, e);
        }
        finally
        {
            if (connection != null)
                connection.disconnect();

            if (!ok && part.exists() && !part.delete())
                Log.w(TAG, "a partial video was not deleted: " + part.getName());
        }
    }
}
