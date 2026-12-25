// Prefetched videos on Android (SPEC.md, "prefetch"): one file per url in <cacheDir>/defold-video, named by the SHA-1
// of the url. A file is downloaded into a .part file, checked and renamed, so a file with the final name was a whole
// video when it came. Every prefetch deletes what is not in its list, then downloads the missing ones one at a time.
//
// Threads: the engine calls prefetch, acquire and shutdown, the UI thread calls release and discard, downloads run on
// the worker. Files are deleted under `lock`, so the file of an open video stays where it is.
package com.maningame.video;

import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

final class VideoCache
{
    // The network of the device: VideoNetwork, a fake one in the tests
    interface Gate
    {
        boolean isAllowed(boolean unmetered_only);

        // Calls `allowed` from any thread when there is a network that may be used, also right away. Replaces the last
        // watch
        void watch(boolean unmetered_only, Runnable allowed);

        void unwatch();
    }

    private static final String TAG = "video";
    private static final String EXTENSION = ".mp4";
    private static final String PART = ".part";
    private static final int CONNECT_TIMEOUT_MS = 15000;
    // Also how long a cancelled download may hang on a silent server
    private static final int READ_TIMEOUT_MS = 15000;
    // A running download looks at the network this often: Wi-Fi may turn into a metered one under it
    private static final long NETWORK_CHECK_NS = 1000000000L;
    // Never the last bytes of the device
    private static final long FREE_SPACE = 16L * 1024 * 1024;
    // How many times one prefetch waits for the network, and how many times a url may give a whole file that is not a
    // playable video: a bad one is not downloaded for ever
    private static final int MAX_WAITS = 10;
    private static final int MAX_BAD = 2;
    private static final int MAX_BOXES = 1000;
    private static final int HEAD = 12;

    // Unique names of .part files: after sys.reboot the last download of the old cache may still be closing its own
    private static final AtomicInteger part_number = new AtomicInteger();

    private static final class Request
    {
        final String[] urls;
        final Set<String> keys = new HashSet<String>();
        final long budget;
        final boolean unmetered_only;
        int waits = 0;

        Request(String[] urls, long budget, boolean unmetered_only)
        {
            this.urls = urls;
            this.budget = budget;
            this.unmetered_only = unmetered_only;

            for (String url : urls)
                keys.add(keyOf(url));
        }
    }

    private final File dir;
    private final Gate gate;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();
    // The last prefetch, null before the first one and after shutdown. An older one stops when it sees another here
    private volatile Request request;
    // Keys of the files that open videos play, once per video. Under `lock`
    private final List<String> pins = new ArrayList<String>();
    // Under `lock`
    private final Map<String, Integer> bad = new HashMap<String, Integer>();

    VideoCache(File dir, Gate gate)
    {
        this.dir = dir;
        this.gate = gate;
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

    private File fileOf(String key)
    {
        return new File(dir, key + EXTENSION);
    }

    boolean isComplete(String url)
    {
        return url != null && !url.isEmpty() && fileOf(keyOf(url)).length() > 0;
    }

    // ------------------------------------------------------------------------------------------------------------
    // Playback

    // Path of the complete file, null without one. The file stays until release, whatever prefetch wants meanwhile
    String acquire(String url)
    {
        synchronized (lock)
        {
            if (!isComplete(url))
                return null;

            String key = keyOf(url);
            pins.add(key);
            return fileOf(key).getAbsolutePath();
        }
    }

    // After acquire that gave a path. A file that prefetch did not want any more goes away now
    void release(String url)
    {
        synchronized (lock)
        {
            String key = keyOf(url);
            Request last = request;
            pins.remove(key);

            if (last != null && !last.keys.contains(key) && !pins.contains(key))
                delete(fileOf(key));
        }
    }

    // The player could not play the file: it is not a video for this device, whatever it looks like
    void discard(String url)
    {
        synchronized (lock)
        {
            // Gone by itself: Android cleans the cache folder when it needs space
            if (!isComplete(url))
                return;

            delete(fileOf(keyOf(url)));
            addBad(url);
        }
    }

    private void addBad(String url)
    {
        synchronized (lock)
        {
            Integer count = bad.get(url);
            bad.put(url, count == null ? 1 : count + 1);
        }
    }

    private boolean isBad(String url)
    {
        synchronized (lock)
        {
            Integer count = bad.get(url);
            return count != null && count >= MAX_BAD;
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Prefetch

    // A download that is running goes on when its url is in the new list too: a game that repeats its prefetch does not
    // start it over
    void prefetch(String[] urls, double budget, boolean unmetered_only)
    {
        Request next = new Request(urls, (long)budget, unmetered_only);
        request = next;
        submit(next);
    }

    void shutdown()
    {
        request = null;
        worker.shutdownNow();
        gate.unwatch();
    }

    private void submit(final Request mine)
    {
        try
        {
            worker.execute(new Runnable() {
                @Override
                public void run()
                {
                    if (mine == request)
                        load(mine);
                }
            });
        }
        catch (RejectedExecutionException e)
        {
            // after shutdown
        }
    }

    private void load(Request mine)
    {
        gate.unwatch();
        clean(mine);

        for (String url : mine.urls)
        {
            if (isComplete(url) || isBad(url))
                continue;

            if (mine != request)
                return;

            if (gate.isAllowed(mine.unmetered_only))
                download(url, mine.budget - usedSpace());

            // Not this file only: the rest waits too, and the interrupted one starts again
            if (!isComplete(url) && mine == request && !gate.isAllowed(mine.unmetered_only))
            {
                waitForNetwork(mine);
                return;
            }
        }
    }

    private void waitForNetwork(final Request mine)
    {
        if (mine.waits++ >= MAX_WAITS)
            return;

        gate.watch(mine.unmetered_only, new Runnable() {
            @Override
            public void run()
            {
                submit(mine);
            }
        });

        // shutdown may have come before the watch
        if (request == null)
            gate.unwatch();
    }

    private static void delete(File file)
    {
        if (file.exists() && !file.delete())
            Log.w(TAG, "a cached video was not deleted: " + file.getName());
    }

    private boolean deleteUnpinned(String key)
    {
        synchronized (lock)
        {
            if (pins.contains(key))
                return false;

            delete(fileOf(key));
            return true;
        }
    }

    private long usedSpace()
    {
        File[] files = dir.listFiles();
        long used = 0;

        if (files != null)
        {
            for (File file : files)
                used += file.length();
        }

        return used;
    }

    // Files that nobody wants, broken ones and the ones over the budget go away, on any network
    private void clean(Request mine)
    {
        File[] files = dir.listFiles();

        if (files == null)
            return;

        long used = 0;

        for (File file : files)
        {
            String name = file.getName();
            int dot = name.indexOf('.');
            String key = dot < 0 ? name : name.substring(0, dot);

            if (!name.endsWith(EXTENSION))
                delete(file);
            else if (!mine.keys.contains(key) && !deleteUnpinned(key))
                used += file.length();
        }

        for (String url : mine.urls)
        {
            String key = keyOf(url);
            File file = fileOf(key);
            long size = file.length();

            if (size == 0)
                continue;

            boolean is_wanted = used + size <= mine.budget && isPlayable(file);

            if (is_wanted || !deleteUnpinned(key))
                used += size;
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Download

    // Whether the running download of `url` should stop. The last prefetch decides, not the one that started it
    private boolean isWanted(String url)
    {
        Request last = request;
        return last != null && last.keys.contains(keyOf(url));
    }

    private boolean isAllowedNow()
    {
        Request last = request;
        return last != null && gate.isAllowed(last.unmetered_only);
    }

    // -1 when the server does not tell. getContentLengthLong is not on every Android version
    private static long expectedSize(HttpURLConnection connection)
    {
        String value = connection.getHeaderField("Content-Length");

        try
        {
            return value == null ? -1 : Math.max(-1, Long.parseLong(value.trim()));
        }
        catch (NumberFormatException e)
        {
            return -1;
        }
    }

    private void download(String url, long limit)
    {
        if (!dir.isDirectory() && !dir.mkdirs())
        {
            Log.w(TAG, "the cache folder was not created");
            return;
        }

        String key = keyOf(url);
        File part = new File(dir, key + "." + part_number.incrementAndGet() + PART);
        HttpURLConnection connection = null;

        limit = Math.min(limit, dir.getUsableSpace() - FREE_SPACE);

        try
        {
            connection = (HttpURLConnection)new URL(url).openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(true);
            // A packed answer has another Content-Length than its file
            connection.setRequestProperty("Accept-Encoding", "identity");

            int status = connection.getResponseCode();

            if (status != HttpURLConnection.HTTP_OK)
                throw new IOException("HTTP " + status);

            long expected = expectedSize(connection);

            if (expected > limit)
                throw new IOException("no room for " + expected + " bytes");

            if (!receive(url, connection.getInputStream(), part, expected, limit))
                return;

            if (!isPlayable(part))
            {
                addBad(url);
                throw new IOException("not a whole video");
            }

            synchronized (lock)
            {
                if (isWanted(url) && !part.renameTo(fileOf(key)))
                    throw new IOException("the file was not renamed");
            }
        }
        catch (Exception e)
        {
            Log.w(TAG, "prefetch failed for " + url + ": " + e);
        }
        finally
        {
            if (connection != null)
                connection.disconnect();

            delete(part);
        }
    }

    // The body into the file. False when the download was stopped, an exception when it is no good
    private boolean receive(String url, InputStream in, File part, long expected, long limit) throws IOException
    {
        FileOutputStream out = new FileOutputStream(part);
        byte[] buffer = new byte[64 * 1024];
        byte[] head = new byte[HEAD];
        long total = 0;
        long checked = System.nanoTime();

        try
        {
            int read;

            while ((read = in.read(buffer)) != -1)
            {
                if (!isWanted(url))
                    return false;

                if (System.nanoTime() - checked >= NETWORK_CHECK_NS)
                {
                    checked = System.nanoTime();

                    if (!isAllowedNow())
                        return false;
                }

                // An error page sent as 200 stops here, not after the whole of it. The type in the answer tells
                // nothing: servers give videos as octet-stream and pages as anything
                if (total < HEAD)
                {
                    System.arraycopy(buffer, 0, head, (int)total, (int)Math.min(read, HEAD - total));

                    if (total + read >= HEAD && !isContainer(head))
                        throw new IOException("the answer is not a video");
                }

                total += read;

                if (total > limit)
                    throw new IOException("over the budget or the free space");

                out.write(buffer, 0, read);
            }

            if (expected >= 0 && expected != total)
                throw new IOException(total + " bytes instead of " + expected);

            // The name must not get to the disk before the data
            out.getFD().sync();
            return true;
        }
        finally
        {
            out.close();
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // What a video looks like

    private static boolean isBoxed(byte[] head)
    {
        String type = new String(head, 4, 4, StandardCharsets.ISO_8859_1);

        return type.equals("ftyp") || type.equals("moov") || type.equals("mdat") || type.equals("free") ||
            type.equals("skip") || type.equals("wide");
    }

    // MP4, 3GP, MOV or WebM, MKV
    private static boolean isContainer(byte[] head)
    {
        boolean is_matroska = (head[0] & 0xff) == 0x1a && (head[1] & 0xff) == 0x45 && (head[2] & 0xff) == 0xdf &&
            (head[3] & 0xff) == 0xa3;

        return is_matroska || isBoxed(head);
    }

    // MP4 must have a whole index and whole media: a file cut in the middle loses one of them. Only the headers of the
    // top level boxes are read
    static boolean isPlayable(File file)
    {
        try
        {
            RandomAccessFile in = new RandomAccessFile(file, "r");

            try
            {
                long length = in.length();
                byte[] head = new byte[HEAD];

                if (length < HEAD)
                    return false;

                in.readFully(head);

                if (!isContainer(head))
                    return false;

                return !isBoxed(head) || hasWholeBoxes(in, length);
            }
            finally
            {
                in.close();
            }
        }
        catch (IOException e)
        {
            return false;
        }
    }

    private static boolean hasWholeBoxes(RandomAccessFile in, long length) throws IOException
    {
        boolean has_index = false;
        boolean has_media = false;
        long at = 0;

        for (int i = 0; i < MAX_BOXES && length - at >= 8; ++i)
        {
            in.seek(at);
            long size = in.readInt() & 0xffffffffL;
            int type = in.readInt();

            if (size == 1 && length - at >= 16)
                size = in.readLong();
            else if (size == 0)
                size = length - at;

            if (size < 8 || size > length - at)
                return false;

            has_index = has_index || type == 0x6d6f6f76;                        // moov
            has_media = has_media || type == 0x6d646174 || type == 0x6d6f6f66;  // mdat, moof

            // What comes after them does not matter
            if (has_index && has_media)
                return true;

            at += size;
        }

        return false;
    }
}
