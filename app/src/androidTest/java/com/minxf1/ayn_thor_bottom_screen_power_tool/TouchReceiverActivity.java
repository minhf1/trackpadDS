package com.minxf1.ayn_thor_bottom_screen_power_tool;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

/** Runs under the test APK's UID and records complete touch sequences. */
public final class TouchReceiverActivity extends Activity {
    private String token;
    private long downTime = -1L;
    private int tapCount;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        token = getIntent().getStringExtra("token");
        if (token == null) {
            finish();
            return;
        }
        getWindow().setDecorFitsSystemWindows(false);
        View panel = new View(this);
        panel.setBackgroundColor(Color.rgb(28, 56, 84));
        setContentView(panel);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || token == null) return;
        Log.i("TrackpadTouchReceiver", token + " ready " + Process.myUid() + " " + getDisplay().getDisplayId());
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downTime = event.getDownTime();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (action == MotionEvent.ACTION_UP && downTime == event.getDownTime()) {
                Log.i("TrackpadTouchReceiver", token + " tap " + (++tapCount)
                        + " " + event.getRawX() + " " + event.getRawY());
            }
            downTime = -1L;
        }
        return true;
    }
}
