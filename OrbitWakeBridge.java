package local.orbit;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;

public class OrbitWakeBridge extends AccessibilityService {
    private long lastTrigger = 0;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        if (!getSharedPreferences("orbit", 0).getBoolean("xiaoai_bridge", true)) return;

        CharSequence pkgCs = event.getPackageName();
        CharSequence clsCs = event.getClassName();
        String pkg = pkgCs != null ? pkgCs.toString() : "";
        String cls = clsCs != null ? clsCs.toString() : "";
        if (!pkg.equals("com.miui.voiceassist") && !pkg.equals("com.miui.voiceassistoverlay")) return;

        // Allow XiaoAI settings & wake-word enrollment screens to stay open so the user can configure DSP wake.
        String lower = cls.toLowerCase();
        if (lower.contains("setting") || lower.contains("enroll") || lower.contains("trigger")
                || lower.contains("guide") || lower.contains("pref") || lower.contains("wake")) {
            return;
        }

        long now = SystemClock.elapsedRealtime();
        if (now - lastTrigger < 1800) return;
        lastTrigger = now;

        // Dismiss XiaoAI so it immediately releases the microphone, then launch Orbit in voice mode.
        performGlobalAction(GLOBAL_ACTION_BACK);
        handler.postDelayed(() -> {
            Intent i = new Intent(this, Main.class);
            i.setAction(Intent.ACTION_ASSIST);
            i.putExtra("orbit_voice", true);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
        }, 220);
    }

    @Override
    public void onInterrupt() {}
}
