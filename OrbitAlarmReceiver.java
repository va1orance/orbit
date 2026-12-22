package local.orbit;

import android.app.*;
import android.content.*;
import android.os.Build;

/**
 * Fires scheduled Orbit tasks/reminders with a one-tap notification that executes the agent prompt.
 */
public class OrbitAlarmReceiver extends BroadcastReceiver {
    private static final String CHANNEL_ID = "orbit_schedule_channel";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String id = intent.getStringExtra("job_id");
        String title = intent.getStringExtra("job_title");
        String prompt = intent.getStringExtra("job_prompt");
        if (title == null || title.isEmpty()) title = "Orbit Scheduled Task";
        if (id != null) ScheduleEngine.onJobFired(ctx, id);

        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Orbit Schedules & Reminders", NotificationManager.IMPORTANCE_HIGH);
            nm.createNotificationChannel(ch);
        }

        Intent open = new Intent(ctx, Main.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (prompt != null && !prompt.isEmpty()) {
            open.putExtra("orbit_prompt", prompt);
            open.putExtra("orbit_internal_token", SecurePrefs.getInternalToken(ctx));
        }
        PendingIntent pi = PendingIntent.getActivity(ctx, (id != null ? id.hashCode() : 1), open,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        if (nm != null) {
            Notification n = new Notification.Builder(ctx, CHANNEL_ID)
                .setContentTitle("Orbit · " + title)
                .setContentText(prompt != null && !prompt.isEmpty() ? prompt : "Tap to open Orbit")
                .setSmallIcon(ctx.getApplicationInfo().icon)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build();
            nm.notify((int) (System.currentTimeMillis() % 100000), n);
        }
    }
}
