// A game in the place of Defold: one thread updates the real core and the real backend 30 times a second and stops with
// the app in the background, as the engine does. Commands come with intents, events go to the log (test/device.js).
package com.maningame.video.test;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.view.View;

import java.util.concurrent.ConcurrentLinkedQueue;

public final class MainActivity extends Activity
{
    private static final String TAG = "videotest";

    private final ConcurrentLinkedQueue<String> commands = new ConcurrentLinkedQueue<String>();
    private volatile boolean is_resumed = false;
    private volatile boolean is_done = false;

    @Override
    protected void onCreate(Bundle state)
    {
        super.onCreate(state);
        View view = new View(this);
        view.setBackgroundColor(Color.MAGENTA);
        setContentView(view);
        System.loadLibrary("video_test");
        take(getIntent());

        new Thread("engine") {
            @Override
            public void run() { loop(); }
        }.start();
    }

    @Override
    protected void onNewIntent(Intent intent) { take(intent); }

    @Override
    protected void onResume()
    {
        super.onResume();
        is_resumed = true;
    }

    @Override
    protected void onPause()
    {
        super.onPause();
        is_resumed = false;
    }

    @Override
    protected void onDestroy()
    {
        super.onDestroy();
        is_done = true;
    }

    private void take(Intent intent)
    {
        String command = intent.getStringExtra("cmd");

        if (command != null)
            commands.add(command);
    }

    private static double now() { return System.nanoTime() / 1e9; }

    private void loop()
    {
        Log.i(TAG, "created " + Engine.create(this));
        int frame = 0;

        while (!is_done)
        {
            if (is_resumed)
            {
                String command = commands.poll();

                if (command != null)
                    run(command.split("\\|"));

                for (String event : Engine.update(now()).split(";"))
                {
                    if (!event.isEmpty())
                        Log.i(TAG, event);
                }

                if (++frame % 5 == 0 && Engine.time() >= 0)
                    Log.i(TAG, "time " + Engine.time());
            }

            try
            {
                Thread.sleep(33);
            }
            catch (InterruptedException e)
            {
                return;
            }
        }

        Engine.destroy();
    }

    private void run(String[] command)
    {
        String name = command[0];

        if (name.equals("play"))
            Log.i(TAG, "play " + Engine.play(command[1], Double.parseDouble(command[2]), Double.parseDouble(command[3]), now()));
        else if (name.equals("prefetch"))
            Engine.prefetch(command[3].split(","), 1, Double.parseDouble(command[1]), command[2].equals("unmetered"));
        else if (name.equals("cached"))
            Log.i(TAG, "cached " + Engine.isCached(command[1]));
        else if (name.equals("close"))
            Engine.close();
        else if (name.equals("reboot"))
        {
            Engine.destroy();
            Engine.create(this);
        }

        Log.i(TAG, "done " + name);
    }
}
