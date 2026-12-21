package local.orbit;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 100% native Orbit UI automation engine (replaces Tasker + AutoInput).
 * Zero idle overhead: onAccessibilityEvent does nothing; actions only run when invoked.
 */
public class OrbitAutomationService extends AccessibilityService {
    private static volatile OrbitAutomationService instance;
    private static final Handler mainHandler = new Handler(Looper.getMainLooper());
    private long lastWakeHandoff = 0;

    public interface RunCallback {
        void onDone(boolean ok, String summary);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Lightweight Mi AI (XiaoAI) Hexagon DSP wake handoff: 0% overhead for all other apps.
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();
        if (!"com.miui.voiceassist".equals(pkg) && !"com.miui.voiceassistoverlay".equals(pkg)) return;

        boolean enabled = getSharedPreferences("orbit", 0).getBoolean("xiaoai_bridge", true);
        if (!enabled) return;

        // Allow XiaoAI settings / wake-word enrollment screens to open normally without intercepting.
        CharSequence clsCs = event.getClassName();
        String cls = clsCs != null ? clsCs.toString().toLowerCase(Locale.US) : "";
        if (cls.contains("setting") || cls.contains("enroll") || cls.contains("wake") || cls.contains("guide")
            || cls.contains("train") || cls.contains("permission") || cls.contains("wizard")) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now - lastWakeHandoff < 2000) return;
        lastWakeHandoff = now;

        // Dismiss XiaoAI immediately to release the mic, then launch Orbit straight into voice listening!
        performGlobalAction(GLOBAL_ACTION_BACK);
        mainHandler.postDelayed(() -> {
            try {
                Intent i = new Intent(this, Main.class);
                i.setAction(Intent.ACTION_ASSIST);
                i.putExtra("orbit_voice", true);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                startActivity(i);
            } catch (Exception ignored) {}
        }, 220);
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    public static boolean isRunning() {
        return instance != null;
    }

    private static AccessibilityNodeInfo findNode(AccessibilityNodeInfo root, String query, boolean byId, boolean editableOnly) {
        if (root == null) return null;
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        Deque<AccessibilityNodeInfo> stack = new ArrayDeque<>();
        stack.push(root);
        AccessibilityNodeInfo fallback = null;
        while (!stack.isEmpty()) {
            AccessibilityNodeInfo n = stack.pop();
            if (n == null) continue;
            if (editableOnly) {
                if (n.isEditable()) {
                    if (q.isEmpty()) return n;
                    String t = str(n.getText()) + " " + str(n.getContentDescription()) + " " + str(n.getHintText()) + " " + str(n.getViewIdResourceName());
                    if (t.toLowerCase(Locale.US).contains(q)) return n;
                    if (fallback == null) fallback = n;
                }
            } else if (byId) {
                String id = str(n.getViewIdResourceName()).toLowerCase(Locale.US);
                if (!q.isEmpty() && id.contains(q)) return n;
            } else {
                String txt = str(n.getText()).toLowerCase(Locale.US);
                String desc = str(n.getContentDescription()).toLowerCase(Locale.US);
                if (!q.isEmpty()) {
                    if (txt.equals(q) || desc.equals(q)) return n;
                    if (fallback == null && (txt.contains(q) || desc.contains(q))) fallback = n;
                }
            }
            for (int i = n.getChildCount() - 1; i >= 0; i--) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) stack.push(c);
            }
        }
        return fallback;
    }

    private static String str(CharSequence cs) {
        return cs == null ? "" : cs.toString();
    }

    public static boolean clickMatch(String query, boolean byId, int timeoutMs) {
        OrbitAutomationService svc = instance;
        if (svc == null) return false;
        long deadline = System.currentTimeMillis() + Math.max(timeoutMs, 300);
        while (System.currentTimeMillis() < deadline) {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root != null) {
                AccessibilityNodeInfo target = findNode(root, query, byId, false);
                if (target != null) {
                    AccessibilityNodeInfo clickable = target;
                    while (clickable != null && !clickable.isClickable()) {
                        clickable = clickable.getParent();
                    }
                    if (clickable != null && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true;
                    }
                    Rect r = new Rect();
                    target.getBoundsInScreen(r);
                    if (r.width() > 0 && r.height() > 0) {
                        return tapSync(r.exactCenterX(), r.exactCenterY());
                    }
                }
            }
            sleep(150);
        }
        return false;
    }

    public static boolean waitForText(String query, int timeoutMs) {
        OrbitAutomationService svc = instance;
        if (svc == null) return false;
        long deadline = System.currentTimeMillis() + Math.max(timeoutMs, 500);
        while (System.currentTimeMillis() < deadline) {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root != null && findNode(root, query, false, false) != null) return true;
            sleep(150);
        }
        return false;
    }

    public static boolean typeText(String text, String targetHint, int timeoutMs) {
        OrbitAutomationService svc = instance;
        if (svc == null) return false;
        long deadline = System.currentTimeMillis() + Math.max(timeoutMs, 500);
        while (System.currentTimeMillis() < deadline) {
            AccessibilityNodeInfo root = svc.getRootInActiveWindow();
            if (root != null) {
                AccessibilityNodeInfo field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (field == null || !field.isEditable()) {
                    field = findNode(root, targetHint, false, true);
                }
                if (field != null) {
                    field.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                    field.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    Bundle args = new Bundle();
                    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
                    if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true;
                }
            }
            sleep(150);
        }
        return false;
    }

    public static boolean tapSync(float x, float y) {
        OrbitAutomationService svc = instance;
        if (svc == null) return false;
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription gd = new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(p, 0, 60))
            .build();
        return dispatchSync(svc, gd);
    }

    public static boolean swipeSync(float x1, float y1, float x2, float y2, long durMs) {
        OrbitAutomationService svc = instance;
        if (svc == null) return false;
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        GestureDescription gd = new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(80, durMs)))
            .build();
        return dispatchSync(svc, gd);
    }

    private static boolean dispatchSync(OrbitAutomationService svc, GestureDescription gd) {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean(false);
        mainHandler.post(() -> {
            boolean sent = svc.dispatchGesture(gd, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) { ok.set(true); latch.countDown(); }
                @Override public void onCancelled(GestureDescription d) { ok.set(false); latch.countDown(); }
            }, null);
            if (!sent) latch.countDown();
        });
        try { latch.await(3, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return ok.get();
    }

    public static boolean performGlobal(String action) {
        OrbitAutomationService svc = instance;
        if (svc == null) return false;
        String a = action == null ? "" : action.trim().toLowerCase(Locale.US);
        int code;
        switch (a) {
            case "home": code = GLOBAL_ACTION_HOME; break;
            case "back": code = GLOBAL_ACTION_BACK; break;
            case "recents": code = GLOBAL_ACTION_RECENTS; break;
            case "notifications": code = GLOBAL_ACTION_NOTIFICATIONS; break;
            case "quick_settings": code = GLOBAL_ACTION_QUICK_SETTINGS; break;
            case "lock": case "lock_screen": code = GLOBAL_ACTION_LOCK_SCREEN; break;
            case "screenshot": code = GLOBAL_ACTION_TAKE_SCREENSHOT; break;
            case "power": case "power_dialog": code = GLOBAL_ACTION_POWER_DIALOG; break;
            default: return false;
        }
        return svc.performGlobalAction(code);
    }

    /** Captures the live screen via AccessibilityService.takeScreenshot (API 30+, zero popups) as a compact JPEG base64 string. */
    public static String captureScreenBase64() {
        OrbitAutomationService svc = instance;
        if (svc == null) return null;
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> ref = new AtomicReference<>(null);
        try {
            svc.takeScreenshot(Display.DEFAULT_DISPLAY, svc.getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult res) {
                    try {
                        HardwareBuffer hb = res.getHardwareBuffer();
                        Bitmap hw = Bitmap.wrapHardwareBuffer(hb, res.getColorSpace());
                        hb.close();
                        if (hw != null) {
                            Bitmap sw = hw.copy(Bitmap.Config.ARGB_8888, false);
                            hw.recycle();
                            if (sw != null) {
                                int targetW = 540;
                                int targetH = Math.max(1, Math.round(sw.getHeight() * (targetW / (float) sw.getWidth())));
                                Bitmap scaled = Bitmap.createScaledBitmap(sw, targetW, targetH, true);
                                sw.recycle();
                                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                                scaled.compress(Bitmap.CompressFormat.JPEG, 68, baos);
                                scaled.recycle();
                                ref.set(Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP));
                            }
                        }
                    } catch (Throwable ignored) {}
                    latch.countDown();
                }

                @Override
                public void onFailure(int errorCode) {
                    latch.countDown();
                }
            });
            latch.await(4, TimeUnit.SECONDS);
        } catch (Throwable ignored) {}
        return ref.get();
    }

    public static String readScreen(int maxItems) {
        OrbitAutomationService svc = instance;
        if (svc == null) return "Orbit Automation Service is not enabled.";
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        if (root == null) return "No active window.";
        StringBuilder sb = new StringBuilder();
        sb.append("App: ").append(str(root.getPackageName())).append("\n");
        Deque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        Set<String> seen = new HashSet<>();
        int count = 0;
        Rect r = new Rect();
        while (!q.isEmpty() && count < maxItems) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            String t = str(n.getText()).trim();
            String d = str(n.getContentDescription()).trim();
            String label = !t.isEmpty() ? t : d;
            if (!label.isEmpty()) {
                String clean = label.replace('\n', ' ');
                if (clean.length() > 90) clean = clean.substring(0, 90) + "…";
                n.getBoundsInScreen(r);
                String coord = (r.width() > 0 && r.height() > 0) ? (" (" + r.centerX() + "," + r.centerY() + ")") : "";
                String key = clean + coord;
                if (seen.add(key)) {
                    sb.append(n.isEditable() ? "[input] " : n.isClickable() ? "[btn] " : "- ")
                      .append(clean).append(coord).append("\n");
                    count++;
                }
            }
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return sb.toString().trim();
    }

    private static String subst(String s, String par1, String par2) {
        if (s == null) return "";
        return s.replace("{{par1}}", par1 == null ? "" : par1)
                .replace("{{par2}}", par2 == null ? "" : par2)
                .replace("%par1", par1 == null ? "" : par1)
                .replace("%par2", par2 == null ? "" : par2);
    }

    public static void runMacroAsync(Context ctx, JSONArray steps, String par1, String par2, RunCallback cb) {
        new Thread(() -> {
            int done = 0;
            StringBuilder log = new StringBuilder();
            for (int i = 0; i < steps.length(); i++) {
                JSONObject st = steps.optJSONObject(i);
                if (st == null) continue;
                String type = st.optString("type", "").trim().toLowerCase(Locale.US);
                int timeout = st.optInt("timeout_ms", 4000);
                boolean ok = true;
                try {
                    switch (type) {
                        case "launch_app": {
                            String app = subst(st.optString("app", st.optString("pkg", "")), par1, par2);
                            String res = AbilityEngine.openApp(ctx, app);
                            ok = !res.startsWith("App not found");
                            log.append("open(").append(app).append(") ");
                            sleep(st.optInt("wait_ms", 700));
                            break;
                        }
                        case "wait": {
                            sleep(st.optInt("ms", 600));
                            break;
                        }
                        case "wait_for_text": {
                            String q = subst(st.optString("text", ""), par1, par2);
                            ok = waitForText(q, timeout);
                            log.append("wait(").append(q).append(ok ? ") " : " FAIL) ");
                            break;
                        }
                        case "click_text":
                        case "autoinput_click": {
                            String q = subst(st.optString("text", ""), par1, par2);
                            ok = clickMatch(q, false, timeout);
                            log.append("click(").append(q).append(ok ? ") " : " FAIL) ");
                            sleep(250);
                            break;
                        }
                        case "click_id": {
                            String id = subst(st.optString("id", ""), par1, par2);
                            ok = clickMatch(id, true, timeout);
                            log.append("clickId(").append(id).append(ok ? ") " : " FAIL) ");
                            sleep(250);
                            break;
                        }
                        case "type_text":
                        case "autoinput_write": {
                            String t = subst(st.optString("text", ""), par1, par2);
                            String target = subst(st.optString("target", ""), par1, par2);
                            ok = typeText(t, target, timeout);
                            log.append("type(").append(ok ? "ok" : "FAIL").append(") ");
                            sleep(200);
                            break;
                        }
                        case "tap": {
                            ok = tapSync((float) st.optDouble("x", 0), (float) st.optDouble("y", 0));
                            log.append("tap ");
                            sleep(200);
                            break;
                        }
                        case "swipe": {
                            ok = swipeSync(
                                (float) st.optDouble("x1", 500), (float) st.optDouble("y1", 1500),
                                (float) st.optDouble("x2", 500), (float) st.optDouble("y2", 500),
                                st.optLong("ms", 300));
                            log.append("swipe ");
                            sleep(250);
                            break;
                        }
                        case "global":
                        case "autoinput_global": {
                            String act = subst(st.optString("action", "home"), par1, par2);
                            ok = performGlobal(act);
                            log.append("global(").append(act).append(") ");
                            sleep(250);
                            break;
                        }
                        case "url": {
                            String u = subst(st.optString("url", ""), par1, par2);
                            Intent in = new Intent(Intent.ACTION_VIEW, Uri.parse(u));
                            in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            ctx.startActivity(in);
                            log.append("url ");
                            sleep(500);
                            break;
                        }
                        case "toast":
                        case "flash": {
                            String msg = subst(st.optString("text", ""), par1, par2);
                            mainHandler.post(() -> Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show());
                            break;
                        }
                        default:
                            break;
                    }
                } catch (Exception e) {
                    ok = false;
                    log.append("err(").append(e.getMessage()).append(") ");
                }
                if (ok) done++;
                else if (st.optBoolean("required", false)) break;
            }
            final boolean allOk = (done == steps.length());
            String summary = done + "/" + steps.length() + " steps · " + log.toString().trim();
            if (cb != null) mainHandler.post(() -> cb.onDone(allOk, summary));
        }, "orbit-macro").start();
    }

    private static void sleep(int ms) {
        try { Thread.sleep(Math.max(0, ms)); } catch (InterruptedException ignored) {}
    }
}
