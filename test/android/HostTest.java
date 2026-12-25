// Android on the host (test/android.sh): sessions of the overlay through the real core, then the cache against a real
// HTTP server and VideoNetwork against a fake ConnectivityManager.
import android.app.Activity;
import android.media.MediaPlayer;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.Handler;
import android.view.PixelCopy;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class HostTest
{
    private static int total = 0;
    private static int failed = 0;

    private static void check(String title, boolean ok, Object detail)
    {
        ++total;

        if (!ok)
        {
            ++failed;
            System.out.println("FAIL   " + title + (detail == null ? "" : " — " + detail));
        }
    }

    private static void check(String title, boolean ok) { check(title, ok, null); }

    private static void same(String title, Object got, Object want)
    {
        check(title, want.equals(got), "got \"" + got + "\", want \"" + want + "\"");
    }

    // ------------------------------------------------------------------------------------------------------------
    // Server

    private static final class Answer
    {
        int status = 200;
        byte[] body = new byte[0];
        String length = "real";     // the header as it is, "real" for the size of the body, null for none
        String type = "application/octet-stream";
        int chunk = 0;              // bytes at a time, with `pause_ms` between
        int pause_ms = 0;

        Answer(byte[] body) { this.body = body; }
    }

    private static final Map<String, Answer> answers = new ConcurrentHashMap<String, Answer>();
    private static final List<String> asked = Collections.synchronizedList(new ArrayList<String>());
    private static final List<String> cut = Collections.synchronizedList(new ArrayList<String>());
    private static ServerSocket server;

    private static void serve() throws IOException
    {
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread thread = new Thread(() -> {
            while (true)
            {
                try
                {
                    Socket socket = server.accept();
                    Thread client = new Thread(() -> answer(socket));
                    client.setDaemon(true);
                    client.start();
                }
                catch (IOException e)
                {
                    return;
                }
            }
        });
        thread.setDaemon(true);
        thread.start();
    }

    private static void answer(Socket socket)
    {
        String path = "";

        try
        {
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream request = new ByteArrayOutputStream();

            while (!request.toString("ISO-8859-1").endsWith("\r\n\r\n"))
            {
                int c = in.read();

                if (c < 0)
                    return;

                request.write(c);
            }

            path = request.toString("ISO-8859-1").split(" ")[1];
            asked.add(path);
            Answer answer = answers.get(path);
            OutputStream out = socket.getOutputStream();
            String head = "HTTP/1.1 " + answer.status + " X\r\nConnection: close\r\nContent-Type: " + answer.type + "\r\n";

            if (answer.length != null)
                head += "Content-Length: " + (answer.length.equals("real") ? answer.body.length : answer.length) + "\r\n";

            out.write((head + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            int step = answer.chunk > 0 ? answer.chunk : Math.max(1, answer.body.length);

            for (int at = 0; at < answer.body.length; at += step)
            {
                out.write(answer.body, at, Math.min(step, answer.body.length - at));
                out.flush();

                if (answer.pause_ms > 0)
                    Thread.sleep(answer.pause_ms);
            }

            socket.close();
        }
        catch (Exception e)
        {
            cut.add(path);
        }
    }

    private static int count(List<String> list, String path) { return Collections.frequency(list, path); }

    private static String url(String path) { return "http://127.0.0.1:" + server.getLocalPort() + path; }

    // A file of `size` bytes that looks like MP4
    private static byte[] mp4(int size)
    {
        try
        {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(16);
            out.writeBytes("ftypisom");
            out.writeInt(0);
            out.writeInt(16);
            out.writeBytes("moov");
            out.writeLong(0);
            out.writeInt(size - 32);
            out.writeBytes("mdat");
            out.write(new byte[size - 40]);
            return bytes.toByteArray();
        }
        catch (IOException e)
        {
            throw new RuntimeException(e);
        }
    }

    private static final byte[] HTML =
        "<!DOCTYPE html><html><body>502 Bad Gateway, try again later</body></html>".getBytes(StandardCharsets.UTF_8);

    // ------------------------------------------------------------------------------------------------------------
    // Device

    private static Activity activity;
    private static ConnectivityManager network;
    private static double now = 0;
    private static int device_number = 0;

    private static void device() throws IOException
    {
        activity = new Activity();
        activity.cache_dir = Files.createTempDirectory("device" + ++device_number).toFile();
        network = new ConnectivityManager();
        network.set(false);
        activity.connectivity = network;
        MediaPlayer.last = null;
        Build.VERSION.SDK_INT = 34;
        check("engine created", Engine.create(activity));
    }

    private static File dir() { return new File(activity.cache_dir, "defold-video"); }

    private static List<String> files()
    {
        String[] names = dir().list();
        List<String> out = new ArrayList<String>(names == null ? Collections.<String>emptyList() : Arrays.asList(names));
        Collections.sort(out);
        return out;
    }

    private static long bytes()
    {
        long sum = 0;
        File[] all = dir().listFiles();

        for (File file : all == null ? new File[0] : all)
            sum += file.length();

        return sum;
    }

    private interface Condition { boolean is(); }

    private static boolean wait(Condition condition, int ms) throws InterruptedException
    {
        for (int i = 0; i < ms / 5; ++i)
        {
            if (condition.is())
                return true;

            Thread.sleep(5);
        }

        return condition.is();
    }

    // Frames of the engine; the UI thread runs between them
    private static String frames(int count)
    {
        StringBuilder out = new StringBuilder();

        for (int i = 0; i < count; ++i)
        {
            now += 0.1;
            Handler.run(100);
            out.append(Engine.update(now));
        }

        return out.toString();
    }

    private static SurfaceHolder holder() { return ((SurfaceView)activity.windows.root.child).getHolder(); }

    private static MediaPlayer play(String url)
    {
        check("play " + url, Engine.play(url, 2, 2, now));
        Handler.run(0);
        holder().create();
        same("no events in the frame of play", frames(1), "");
        return MediaPlayer.last;
    }

    // ------------------------------------------------------------------------------------------------------------
    // Sessions

    private static void sessionEnds()
    {
        MediaPlayer player = play("http://x/a.mp4");
        same("nothing before the first frame", frames(2), "");
        player.prepared();
        same("prepared is not started", frames(2), "");
        player.frame();
        player.position = 1000;
        same("the first frame starts", frames(1), "started 640x360;");
        frames(3);
        check("the time goes on", Math.abs(Engine.time() - 1) < 1e-9, Engine.time());
        player.completed();
        same("the end", frames(1), "ended;");
        player.error(1, -1004);
        same("an error after the end changes nothing", frames(3), "");
        Engine.close();
        frames(1);
        same("the player is released", player.state, "released");
        check("the window is gone", activity.windows.root == null);
        check("nothing is left on the UI thread", Handler.size() == 0, Handler.size());

        player = play("http://x/short.mp4");
        player.prepared();
        player.frame();
        player.completed();
        same("a video shorter than a frame of the engine", frames(1), "started 640x360;ended;");
        Engine.close();
        frames(1);
    }

    private static void sessionWithoutPicture()
    {
        MediaPlayer player = play("http://x/a.mp4");
        player.prepared();
        player.completed();
        same("the end without a frame is an error", frames(5), "error decode;");
        same("the player is released by the error", player.state, "released");

        player = play("http://x/sound.mp4");
        player.tracks = new MediaPlayer.TrackInfo[] {new MediaPlayer.TrackInfo(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)};
        player.prepared();
        same("a sound file never plays", player.starts, 0);
        same("a sound file is not a video", frames(2), "error source;");

        player = play("http://x/a.mp4");
        player.prepared();
        player.info(805);
        player.completed();
        same("the decoder of the picture failed at the start", frames(2), "error decode;");

        player = play("http://x/a.mp4");
        player.prepared();
        player.frame();
        frames(1);
        player.info(805);
        player.completed();
        same("the decoder of the picture failed in the middle", frames(2), "error decode;");

        player = play("http://x/a.mp4");
        player.prepared();
        same("no first frame at all is a timeout", frames(25), "error timeout;");

        player = play("http://x/a.mp4");
        player.prepared();
        player.frame();
        same("a player that stands still is a stall", frames(30), "started 640x360;error stall;");
    }

    private static void sessionErrors()
    {
        MediaPlayer player = play("http://x/a.mp4");
        player.prepared();
        player.frame();
        frames(1);
        player.error(1, -1007);
        player.completed();
        same("an error before the end", frames(3), "error decode;");

        player = play("http://x/a.mp4");
        player.error(1, -1004);
        same("a network error", frames(3), "error network;");

        activity.windows.is_refusing = true;
        check("play without a window", Engine.play("http://x/a.mp4", 2, 2, now));
        same("a refused window", frames(3), "error player;");
        activity.windows.is_refusing = false;
    }

    private static void lateCallbacks()
    {
        MediaPlayer old = play("http://x/a.mp4");
        old.prepared();
        MediaPlayer.OnCompletionListener on_completion = old.on_completion;
        Engine.close();
        // The engine closed it, the UI thread does not know yet
        old.frame();
        old.completed();
        same("reports of a closed session", frames(2), "");
        MediaPlayer player = play("http://x/b.mp4");
        player.prepared();
        on_completion.onCompletion(old);
        old.on_error.onError(old, 1, -1004);
        same("callbacks of a released player", frames(2), "");
        player.frame();
        same("the next session is its own", frames(1), "started 640x360;");
        Engine.close();
        frames(1);
    }

    // The new engine opens its first video before the UI thread closes the last one of the old. Both are the first video
    // of their engine
    private static void reboot()
    {
        MediaPlayer old = play("http://x/a.mp4");
        old.prepared();
        old.frame();
        Engine.destroy();
        check("engine created again", Engine.create(activity));
        check("the first play after a reboot", Engine.play("http://x/c.mp4", 2, 2, now));
        old.completed();
        Engine.update(now += 0.1);
        same("the old video is not a view of the new one", Engine.update(now += 0.1), "");
        Engine.close();
        frames(1);
    }

    private static void background()
    {
        MediaPlayer player = play("http://x/a.mp4");
        // Away while preparing
        holder().destroy();
        same("reset without a surface", player.state, "idle");
        holder().create();
        player.prepared();
        same("from the beginning: nothing was shown", player.seek_to, -1);
        same("started once", player.starts, 1);
        player.frame();
        same("started", frames(1), "started 640x360;");

        player.position = 2500;
        frames(3);
        holder().destroy();
        frames(5);
        holder().create();
        player.prepared();
        same("the exact position, not the key frame before it", player.seek_to + "/" + player.seek_mode, "2500/3");
        same("no start before the seek is done", player.starts, 1);
        player.position = 0;
        frames(3);
        check("the position is not reported during the seek", Math.abs(Engine.time() - 2.5) < 1e-9, Engine.time());

        // Away again during the seek: the position is still the old one
        holder().destroy();
        holder().create();
        player.prepared();
        same("the second return keeps the position", player.seek_to, 2500);
        player.sought();
        same("plays after the seek", player.starts, 2);
        player.frame();
        same("the start is not reported again", frames(1), "");
        PixelCopy.result = 1;
        player.completed();
        same("ends once", frames(1), "ended;");

        // After the end without a copy of the last frame: a seek, still
        holder().destroy();
        holder().create();
        player.prepared();
        same("near the end", player.seek_to + "/" + player.seek_mode, "3500/3");
        player.sought();
        player.frame();
        same("stays paused", player.starts, 2);
        same("no events after the end", frames(5), "");
        check("the time stays at the end", Math.abs(Engine.time() - 4) < 1e-9, Engine.time());
        Engine.close();
        frames(1);

        PixelCopy.result = PixelCopy.SUCCESS;
        player = play("http://x/a.mp4");
        player.prepared();
        player.frame();
        player.completed();
        same("ended with a copy", frames(1), "started 640x360;ended;");
        same("the copy lies under the surface", activity.windows.root.count, 2);
        holder().destroy();
        holder().create();
        same("the player is not needed any more", player.prepares, 1);
        same("no events", frames(3), "");
        Engine.close();
        frames(1);

        player = play("http://x/a.mp4");
        player.prepared();
        player.frame();
        player.completed();
        Engine.close();
        Handler.run(0);
        same("a copy that comes after close", frames(2), "");

        Build.VERSION.SDK_INT = 25;
        player = play("http://x/a.mp4");
        player.prepared();
        player.frame();
        player.position = 2500;
        holder().destroy();
        holder().create();
        player.prepared();
        same("before Android 8.0: the old seek", player.seek_to + "/" + player.seek_mode, "2500/0");
        player.sought();
        same("and it plays", player.starts, 2);
        Engine.close();
        frames(1);
        Build.VERSION.SDK_INT = 34;
    }

    // ------------------------------------------------------------------------------------------------------------
    // Cache through the engine

    private static void prefetch(double budget, boolean unmetered_only, String... paths)
    {
        String[] urls = new String[paths.length];

        for (int i = 0; i < paths.length; ++i)
            urls[i] = url(paths[i]);

        Engine.prefetch(urls, 1, budget, unmetered_only);
    }

    private static boolean waitCached(String path) throws InterruptedException
    {
        return wait(() -> Engine.isCached(url(path)), 3000);
    }

    // Waits until the server got `count` requests of the path and nothing is in work
    private static void settle(String path, int count) throws InterruptedException
    {
        wait(() -> count(asked, path) >= count, 3000);
        Thread.sleep(150);
    }

    private static final double BIG = 32 * 1024 * 1024;

    private static void cacheContent() throws Exception
    {
        answers.put("/ok.mp4", new Answer(mp4(100000)));
        prefetch(BIG, true, "/ok.mp4");
        check("a good video as octet-stream", waitCached("/ok.mp4"));
        same("one file, no parts", files().size(), 1);
        prefetch(BIG, true, "/ok.mp4");
        Thread.sleep(100);
        same("not downloaded again", count(asked, "/ok.mp4"), 1);

        Answer page = new Answer(HTML);
        page.type = "video/mp4";
        answers.put("/page.mp4", page);
        prefetch(BIG, true, "/page.mp4");
        settle("/page.mp4", 1);
        check("an error page sent as 200 is not a video", !Engine.isCached(url("/page.mp4")));
        same("and leaves nothing", files().size(), 0);
        answers.put("/page.mp4", new Answer(mp4(5000)));
        prefetch(BIG, true, "/page.mp4");
        check("the server is well again", waitCached("/page.mp4"));

        // What 1.2.1 could leave in the cache
        File file = dir().listFiles()[0];
        Files.write(file.toPath(), HTML);
        prefetch(BIG, true, "/page.mp4");
        check("a page in the old cache is replaced", wait(() -> file.length() == 5000, 3000), file.length());

        answers.put("/404.mp4", new Answer(mp4(5000)));
        answers.get("/404.mp4").status = 404;
        prefetch(BIG, true, "/404.mp4");
        settle("/404.mp4", 1);
        same("404 leaves nothing", files().size(), 0);

        byte[] half = Arrays.copyOf(mp4(100000), 50000);
        Answer shorter = new Answer(half);
        shorter.length = "100000";
        answers.put("/short.mp4", shorter);
        prefetch(BIG, true, "/short.mp4");
        settle("/short.mp4", 1);
        same("less than Content-Length", files().size(), 0);

        for (String length : new String[] {null, "junk"})
        {
            String path = "/length-" + length + ".mp4";
            Answer unknown = new Answer(mp4(100000));
            unknown.length = length;
            answers.put(path, unknown);
            prefetch(BIG, true, path);
            check("a good video, Content-Length " + length, waitCached(path));
        }

        Answer cut_short = new Answer(half);
        cut_short.length = null;
        answers.put("/cut.mp4", cut_short);

        for (int i = 0; i < 5; ++i)
        {
            prefetch(BIG, true, "/cut.mp4");
            settle("/cut.mp4", Math.min(i + 1, 2));
        }

        same("cut without Content-Length", files().size(), 0);
        same("a file that is always bad is not downloaded for ever", count(asked, "/cut.mp4"), 2);
    }

    private static void cacheBudget() throws Exception
    {
        for (String path : new String[] {"/b1.mp4", "/b2.mp4", "/b3.mp4"})
            answers.put(path, new Answer(mp4(40000)));

        // Lua says one byte each: only the real sizes can hold the budget
        prefetch(100000, true, "/b1.mp4", "/b2.mp4", "/b3.mp4");
        check("the first two fit", waitCached("/b1.mp4") && waitCached("/b2.mp4"));
        settle("/b3.mp4", 1);
        check("the third does not", !Engine.isCached(url("/b3.mp4")));
        check("the budget holds", bytes() <= 100000, bytes());

        prefetch(50000, true, "/b1.mp4", "/b2.mp4");
        check("a smaller budget keeps the first one", wait(() -> files().size() == 1, 3000) && Engine.isCached(url("/b1.mp4")));

        Answer endless = new Answer(mp4(3000000));
        endless.length = null;
        endless.chunk = 50000;
        endless.pause_ms = 5;
        answers.put("/endless.mp4", endless);
        long[] peak = {0};
        prefetch(200000, true, "/endless.mp4");
        wait(() -> { peak[0] = Math.max(peak[0], bytes()); return cut.contains("/endless.mp4"); }, 3000);
        check("a body over the budget is cut on the way", cut.contains("/endless.mp4"));
        check("the part never got over it", peak[0] > 0 && peak[0] <= 200000, peak[0]);
        check("the part is deleted", wait(() -> bytes() == 0, 1000), files());
    }

    private static Answer slow(int size)
    {
        Answer answer = new Answer(mp4(size));
        answer.chunk = 10000;
        answer.pause_ms = 50;
        return answer;
    }

    private static void cacheNetwork() throws Exception
    {
        answers.put("/n1.mp4", slow(100000));
        answers.put("/n2.mp4", new Answer(mp4(5000)));
        prefetch(BIG, true, "/n1.mp4", "/n2.mp4");
        settle("/n1.mp4", 1);
        network.set(true);
        Thread.sleep(900);
        same("nothing new starts on a metered network", count(asked, "/n2.mp4"), 0);
        check("the cache waits for the network", network.callbacks.size() == 1, network.callbacks.size());
        network.set(true);
        Thread.sleep(50);
        same("still metered", count(asked, "/n2.mp4"), 0);
        network.set(false);
        check("goes on back on Wi-Fi", waitCached("/n1.mp4") && waitCached("/n2.mp4"));
        check("and waits no more", wait(() -> network.callbacks.isEmpty(), 1000));

        // A long download is cut in the middle: the network is looked at once a second
        Answer longer = slow(1000000);
        answers.put("/n3.mp4", longer);
        prefetch(BIG, true, "/n3.mp4");
        settle("/n3.mp4", 1);
        network.set(true);
        check("a running download stops on a metered network", wait(() -> cut.contains("/n3.mp4"), 2500));
        check("its part is deleted", wait(() -> bytes() == 0, 1000), files());

        prefetch(BIG, false, "/n2.mp4");
        check("unmetered_only = false downloads on any", waitCached("/n2.mp4"));

        network.set(null);
        answers.put("/n4.mp4", new Answer(mp4(5000)));
        prefetch(BIG, false, "/n4.mp4");
        Thread.sleep(150);
        same("no network, no request", count(asked, "/n4.mp4"), 0);
        network.set(true);
        check("downloads when a network comes", waitCached("/n4.mp4"));

        network.set(null);
        prefetch(BIG, false, "/n1.mp4");
        check("waits again", wait(() -> network.callbacks.size() == 1, 1000));
        network.set(false);
    }

    private static void cacheReplace() throws Exception
    {
        answers.put("/r1.mp4", slow(300000));
        answers.put("/r2.mp4", new Answer(mp4(5000)));
        prefetch(BIG, true, "/r1.mp4");
        settle("/r1.mp4", 1);
        prefetch(BIG, true, "/r2.mp4", "/r1.mp4");
        check("a repeated prefetch does not start a running download over", waitCached("/r1.mp4") && waitCached("/r2.mp4"));
        same("one request", count(asked, "/r1.mp4"), 1);

        answers.put("/r3.mp4", slow(3000000));
        prefetch(BIG, true, "/r3.mp4");
        settle("/r3.mp4", 1);
        prefetch(BIG, true, "/r2.mp4");
        check("a download nobody wants any more stops", wait(() -> cut.contains("/r3.mp4"), 2000));
        check("only the wanted file is left", waitCached("/r2.mp4") && wait(() -> files().size() == 1, 1000), files());
    }

    private static void cachePlayback() throws Exception
    {
        answers.put("/p1.mp4", new Answer(mp4(5000)));
        answers.put("/p2.mp4", new Answer(mp4(6000)));
        prefetch(BIG, true, "/p1.mp4");
        check("cached", waitCached("/p1.mp4"));
        MediaPlayer player = play(url("/p1.mp4"));
        check("the file is played", player.source.startsWith(dir().getPath()), player.source);
        player.prepared();
        player.frame();
        frames(1);
        prefetch(BIG, true, "/p2.mp4");
        check("the other video came", waitCached("/p2.mp4"));
        check("the file of the open video stays", new File(player.source).isFile());
        holder().destroy();
        holder().create();
        same("and opens again after the background", player.state, "preparing");
        Engine.close();
        frames(1);
        check("it goes away with the video", !Engine.isCached(url("/p1.mp4")));
        check("the wanted one stays", Engine.isCached(url("/p2.mp4")));

        // The file looks like a video and does not play
        player = play(url("/p2.mp4"));
        player.error(1, Integer.MIN_VALUE);
        same("the url instead of the broken file", player.source, url("/p2.mp4"));
        check("the broken file is deleted", !Engine.isCached(url("/p2.mp4")));
        player.prepared();
        player.frame();
        player.completed();
        same("a view, no error", frames(1), "started 640x360;ended;");
        Engine.close();
        frames(1);

        prefetch(BIG, true, "/p2.mp4");
        check("downloaded again", waitCached("/p2.mp4"));
        player = play(url("/p2.mp4"));
        player.error(1, Integer.MIN_VALUE);
        player.error(1, Integer.MIN_VALUE);
        same("one try only", player.prepares, 2);
        same("then the error", frames(2), "error player;");
        int requests = count(asked, "/p2.mp4");
        prefetch(BIG, true, "/p2.mp4");
        Thread.sleep(150);
        same("a url that never plays is not downloaded any more", count(asked, "/p2.mp4"), requests);

        prefetch(BIG, true, "/p1.mp4");
        check("cached for the start", waitCached("/p1.mp4"));
        player = play(url("/p1.mp4"));
        player.prepared();
        player.frame();
        frames(1);
        player.error(1, -1007);
        same("an error after the start is an error", frames(1), "error decode;");
        check("the file is deleted", !Engine.isCached(url("/p1.mp4")));

        // Android cleaned the cache folder between play and the surface
        answers.put("/p3.mp4", new Answer(mp4(5000)));
        prefetch(BIG, true, "/p3.mp4");
        check("cached for the cleaning", waitCached("/p3.mp4"));
        check("play", Engine.play(url("/p3.mp4"), 2, 2, now));
        Handler.run(0);

        for (File file : dir().listFiles())
            file.delete();

        holder().create();
        same("the url instead of the missing file", MediaPlayer.last.source, url("/p3.mp4"));
        Engine.close();
        frames(1);
    }

    private static Thread worker()
    {
        for (Thread thread : Thread.getAllStackTraces().keySet())
        {
            if (thread.getName().startsWith("pool-") && thread.isAlive())
                return thread;
        }

        return null;
    }

    private static void cacheShutdown() throws Exception
    {
        answers.put("/s1.mp4", slow(3000000));
        prefetch(BIG, true, "/s1.mp4");
        settle("/s1.mp4", 1);
        check("the worker runs", worker() != null);
        Engine.destroy();
        check("the download stops with the engine", wait(() -> worker() == null, 2000));
        check("and leaves nothing", bytes() == 0, files());

        check("engine created", Engine.create(activity));
        network.set(true);
        prefetch(BIG, true, "/s1.mp4");
        check("waits for Wi-Fi", wait(() -> network.callbacks.size() == 1, 1000));
        Engine.destroy();
        check("nobody waits after the engine", network.callbacks.isEmpty());
        int requests = count(asked, "/s1.mp4");
        network.set(false);
        Thread.sleep(100);
        same("nor downloads", count(asked, "/s1.mp4"), requests);
    }

    private interface Test { void run() throws Exception; }

    private static void run(String title, Test test) throws Exception
    {
        int before = failed;
        device();
        test.run();

        if (!title.equals("shutdown"))
            Engine.destroy();

        Handler.run(1000);
        check(title + ": nothing is left on the UI thread", Handler.size() == 0, Handler.size());
        System.out.println((failed == before ? "  ok   " : "FAILED ") + title);
    }

    public static void main(String[] args) throws Exception
    {
        System.loadLibrary("video_test");
        android.util.Log.is_quiet = System.getenv("VERBOSE") == null;
        serve();
        run("start, end, close", HostTest::sessionEnds);
        run("no picture is not a view", HostTest::sessionWithoutPicture);
        run("errors", HostTest::sessionErrors);
        run("late callbacks", HostTest::lateCallbacks);
        run("sys.reboot", HostTest::reboot);
        run("background", HostTest::background);
        run("content of the cache", HostTest::cacheContent);
        run("budget of the cache", HostTest::cacheBudget);
        run("network of the cache", HostTest::cacheNetwork);
        run("a newer prefetch", HostTest::cacheReplace);
        run("cache and playback", HostTest::cachePlayback);
        run("shutdown", HostTest::cacheShutdown);
        System.out.println(total + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }
}
