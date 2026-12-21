package local.orbit;

import android.content.Context;
import org.json.*;
import java.io.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Persistent local chat history store so users can browse, resume, or delete past conversations. */
public class ChatStore {
    public static class ChatRecord {
        public String id;
        public String title;
        public long updatedAt;
        public List<CloudClient.Turn> turns = new ArrayList<>();
    }

    private static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "chats");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static void save(Context ctx, String id, List<CloudClient.Turn> turns) {
        if (id == null || id.isEmpty() || turns == null || turns.isEmpty()) return;
        try {
            String title = "Conversation";
            for (CloudClient.Turn t : turns) {
                if ("user".equals(t.role) && t.content != null && !t.content.trim().isEmpty()) {
                    title = t.content.trim().replace('\n', ' ');
                    if (title.length() > 64) title = title.substring(0, 64) + "…";
                    break;
                }
            }
            JSONObject root = new JSONObject();
            root.put("id", id);
            root.put("title", title);
            root.put("updatedAt", System.currentTimeMillis());
            JSONArray arr = new JSONArray();
            for (CloudClient.Turn t : turns) {
                JSONObject o = new JSONObject();
                o.put("role", t.role);
                o.put("content", t.content);
                arr.put(o);
            }
            root.put("turns", arr);
            File f = new File(dir(ctx), id + ".json");
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write(root.toString().getBytes(UTF_8));
            }
        } catch (Exception ignored) {}
    }

    public static List<ChatRecord> listAll(Context ctx) {
        List<ChatRecord> out = new ArrayList<>();
        File[] files = dir(ctx).listFiles((d, n) -> n.endsWith(".json"));
        if (files == null) return out;
        for (File f : files) {
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[(int) Math.min(f.length(), 256 * 1024)];
                int n = in.read(buf);
                if (n <= 0) continue;
                JSONObject root = new JSONObject(new String(buf, 0, n, UTF_8));
                ChatRecord r = new ChatRecord();
                r.id = root.optString("id", f.getName().replace(".json", ""));
                r.title = root.optString("title", "Conversation");
                r.updatedAt = root.optLong("updatedAt", f.lastModified());
                JSONArray arr = root.optJSONArray("turns");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        r.turns.add(new CloudClient.Turn(o.optString("role", "user"), o.optString("content", "")));
                    }
                }
                if (!r.turns.isEmpty()) out.add(r);
            } catch (Exception ignored) {}
        }
        out.sort((a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        return out;
    }

    public static void delete(Context ctx, String id) {
        if (id == null || id.isEmpty()) return;
        new File(dir(ctx), id + ".json").delete();
    }

    public static String relativeTime(long ts) {
        long diff = Math.max(0, (System.currentTimeMillis() - ts) / 1000);
        if (diff < 60) return "just now";
        if (diff < 3600) return (diff / 60) + "m ago";
        if (diff < 86400) return (diff / 3600) + "h ago";
        return (diff / 86400) + "d ago";
    }
}
