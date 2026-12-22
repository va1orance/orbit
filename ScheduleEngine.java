package local.orbit;

import android.app.*;
import android.content.*;
import android.os.Build;
import org.json.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * OpenClaw-style Autonomous Scheduled Tasks & Recurring Cron Engine (AlarmManager).
 */
public class ScheduleEngine {
    public static class Job {
        public String id;
        public String title;
        public String prompt;
        public long triggerAtMs;
        public long repeatMinutes; // 0 = one-shot
    }

    private static File storeFile(Context ctx) {
        return new File(ctx.getFilesDir(), "schedules.json");
    }

    public static synchronized List<Job> loadAll(Context ctx) {
        List<Job> out = new ArrayList<>();
        File f = storeFile(ctx);
        if (!f.exists()) return out;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int n = in.read(buf);
            if (n <= 0) return out;
            JSONArray arr = new JSONArray(new String(buf, 0, n, UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Job j = new Job();
                j.id = o.optString("id", "");
                j.title = o.optString("title", "Orbit Task");
                j.prompt = o.optString("prompt", "");
                j.triggerAtMs = o.optLong("trigger_at", 0);
                j.repeatMinutes = o.optLong("repeat_minutes", 0);
                if (!j.id.isEmpty()) out.add(j);
            }
        } catch (Exception ignored) {}
        out.sort((a, b) -> Long.compare(a.triggerAtMs, b.triggerAtMs));
        return out;
    }

    private static synchronized void saveAll(Context ctx, List<Job> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Job j : list) {
                JSONObject o = new JSONObject();
                o.put("id", j.id);
                o.put("title", j.title);
                o.put("prompt", j.prompt);
                o.put("trigger_at", j.triggerAtMs);
                o.put("repeat_minutes", j.repeatMinutes);
                arr.put(o);
            }
            try (FileOutputStream fos = new FileOutputStream(storeFile(ctx))) {
                fos.write(arr.toString(2).getBytes(UTF_8));
            }
        } catch (Exception ignored) {}
    }

    public static synchronized String schedule(Context ctx, String title, String prompt, long delayMinutes, long repeatMinutes) {
        if (title == null || title.trim().isEmpty()) title = "Orbit Scheduled Task";
        if (prompt == null) prompt = "";
        delayMinutes = Math.max(1, delayMinutes);
        Job j = new Job();
        j.id = "job_" + (System.currentTimeMillis() % 1000000);
        j.title = title.trim();
        j.prompt = prompt.trim();
        j.triggerAtMs = System.currentTimeMillis() + delayMinutes * 60_000L;
        j.repeatMinutes = Math.max(0, repeatMinutes);

        List<Job> list = loadAll(ctx);
        list.add(j);
        saveAll(ctx, list);
        armAlarm(ctx, j);

        SimpleDateFormat fmt = new SimpleDateFormat("MMM d, HH:mm", Locale.US);
        return "Scheduled \"" + j.title + "\" (" + j.id + ") for " + fmt.format(new Date(j.triggerAtMs))
            + (j.repeatMinutes > 0 ? (" (repeats every " + j.repeatMinutes + "m)") : "");
    }

    public static void armAlarm(Context ctx, Job j) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent i = new Intent(ctx, OrbitAlarmReceiver.class);
        i.putExtra("job_id", j.id);
        i.putExtra("job_title", j.title);
        i.putExtra("job_prompt", j.prompt);
        i.putExtra("repeat_minutes", j.repeatMinutes);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, j.id.hashCode(), i,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, j.triggerAtMs, pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, j.triggerAtMs, pi);
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized String cancel(Context ctx, String id) {
        List<Job> list = loadAll(ctx);
        boolean removed = list.removeIf(x -> x.id.equalsIgnoreCase(id.trim()));
        if (!removed) return "Schedule not found: " + id;
        saveAll(ctx, list);
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            Intent i = new Intent(ctx, OrbitAlarmReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(ctx, id.trim().hashCode(), i,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
            if (pi != null) am.cancel(pi);
        }
        return "Canceled schedule " + id;
    }

    public static synchronized void onJobFired(Context ctx, String id) {
        List<Job> list = loadAll(ctx);
        Job target = null;
        for (Job j : list) if (j.id.equals(id)) { target = j; break; }
        if (target == null) return;
        if (target.repeatMinutes > 0) {
            target.triggerAtMs = System.currentTimeMillis() + target.repeatMinutes * 60_000L;
            saveAll(ctx, list);
            armAlarm(ctx, target);
        } else {
            list.remove(target);
            saveAll(ctx, list);
        }
    }

    public static String listSummary(Context ctx) {
        List<Job> list = loadAll(ctx);
        if (list.isEmpty()) return "No scheduled tasks.";
        SimpleDateFormat fmt = new SimpleDateFormat("MMM d HH:mm", Locale.US);
        StringBuilder sb = new StringBuilder("Scheduled tasks (" + list.size() + "):\n");
        for (Job j : list) {
            sb.append("- ").append(j.id).append(": ").append(j.title)
              .append(" @ ").append(fmt.format(new Date(j.triggerAtMs)));
            if (j.repeatMinutes > 0) sb.append(" (every ").append(j.repeatMinutes).append("m)");
            if (!j.prompt.isEmpty()) sb.append(" — ").append(j.prompt);
            sb.append("\n");
        }
        return sb.toString().trim();
    }
}
