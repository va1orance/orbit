package local.orbit;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;
import android.util.Log;

/**
 * Bulletproof Power-Button / Assistant Session launcher for HyperOS & Android 15-17.
 * Handles cold start, warm/background start, full-screen apps, lockscreen/AOD, and Bluetooth triggers.
 */
public class OrbitAssistSessionService extends VoiceInteractionSessionService {
    @Override
    public VoiceInteractionSession onNewSession(Bundle args) {
        return new OrbitSession(this);
    }

    static class OrbitSession extends VoiceInteractionSession {
        private static final String TAG = "OrbitAssist";
        private final Handler mainHandler = new Handler(Looper.getMainLooper());

        OrbitSession(Context context) {
            super(context);
        }

        @Override
        public void onCreate() {
            super.onCreate();
            setUiEnabled(false);
        }

        @Override
        public void onShow(Bundle args, int showFlags) {
            super.onShow(args, showFlags);
            Log.i(TAG, "onShow flags=" + showFlags + " fg=" + Main.mainForeground);

            // 1. Wake screen briefly if locked / AOD / screen off
            try {
                PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
                if (pm != null && !pm.isInteractive()) {
                    @SuppressWarnings("deprecation")
                    PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE,
                        "orbit:assist_wake");
                    wl.acquire(2000);
                }
            } catch (Throwable ignored) {}

            // 2. Launch Main with singleTask + foreground flags
            final Intent i = new Intent(getContext(), Main.class);
            i.setAction(Intent.ACTION_ASSIST);
            i.putExtra("orbit_voice", true);
            i.putExtra("orbit_bt_trigger", BluetoothAudioHelper.isBluetoothAudioConnected(getContext()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

            boolean startedPrimary = false;
            try {
                startAssistantActivity(i);
                startedPrimary = true;
            } catch (Throwable t) {
                Log.w(TAG, "startAssistantActivity failed: " + t.getMessage());
            }
            if (!startedPrimary) {
                try { getContext().startActivity(i); } catch (Throwable ignored) {}
            }

            // 3. Watchdog fallback: if Main isn't foreground after 320ms (e.g. HyperOS swallowed startAssistantActivity), retry direct startActivity
            mainHandler.postDelayed(() -> {
                if (!Main.mainForeground) {
                    Log.i(TAG, "Watchdog retry: bringing Orbit Main to front");
                    try { getContext().startActivity(i); } catch (Throwable ignored) {}
                }
            }, 320);

            // 4. Keep session alive 1200ms so Android's BAL privilege token stays valid during cold start under heavy load
            mainHandler.postDelayed(() -> {
                try { hide(); } catch (Throwable ignored) {}
                try { finish(); } catch (Throwable ignored) {}
            }, 1200);
        }
    }
}
