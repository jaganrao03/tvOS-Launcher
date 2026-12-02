package com.techgenius.tvoslauncher;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.WindowManager;

/**
 * Full-screen preview of the ambient screensaver surface.
 *
 * The tvOS Launcher dream is registered as the system screensaver, but this Hisense firmware never
 * activates Android dreams (power-off goes straight to standby), so the surface was unreachable.
 * This activity renders exactly the same AmbientView so it can be seen, and so the now-playing line
 * can be checked. Any key dismisses it.
 */
public class AmbientPreviewActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(new AmbientDream.AmbientView(this));
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            finish();
        }
        return true;
    }
}
