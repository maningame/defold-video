// The UI thread is the thread of the test: posted work runs in order when the test lets the time go
package android.os;

import java.util.ArrayList;
import java.util.List;

public final class Handler
{
    private static final class Entry
    {
        Runnable work;
        long at;
    }

    private static final List<Entry> queue = new ArrayList<Entry>();
    private static long now = 0;

    public Handler(Looper looper) {}

    public boolean post(Runnable work) { return postDelayed(work, 0); }

    public boolean postDelayed(Runnable work, long delay_ms)
    {
        Entry entry = new Entry();
        entry.work = work;
        entry.at = now + delay_ms;
        queue.add(entry);
        return true;
    }

    public void removeCallbacks(Runnable work)
    {
        for (int i = queue.size() - 1; i >= 0; --i)
        {
            if (queue.get(i).work == work)
                queue.remove(i);
        }
    }

    public static int size() { return queue.size(); }

    public static void run(long ms)
    {
        long end = now + ms;

        while (true)
        {
            Entry next = null;

            for (Entry entry : queue)
            {
                if (entry.at <= end && (next == null || entry.at < next.at))
                    next = entry;
            }

            if (next == null)
                break;

            queue.remove(next);
            now = Math.max(now, next.at);
            next.work.run();
        }

        now = end;
    }
}
