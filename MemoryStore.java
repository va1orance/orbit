package local.orbit;

import android.content.Context;
import org.json.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Hermes Agent / OpenClaw-style Persistent Long-Term Memory Store (MEMORY.md + memories.json).
 * Survives across chats and is injected into Orbit's system prompt so Orbit remembers facts & preferences.
 */
public class MemoryStore {
    public static class Entry {
        public String key;
        public String content;
        public String category;
        public long updatedAt;
    }

    private static File dir(Context ctx) {
        File ext = ctx.getExternalFilesDir("memory");
        File d = ext != null ? ext : new File(ctx.getFilesDir(), "memory");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File jsonFile(Context ctx) { return new File(dir(ctx), "memories.json"); }
    public static File memoryMdFile(Context ctx) { return new File(dir(ctx), "MEMORY.md"); }

    public static synchronized List<Entry> loadAll(Context ctx) {
        List<Entry> out = new ArrayList<>();
        File f = jsonFile(ctx);
        if (!f.exists()) return out;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int n = in.read(buf);
            if (n <= 0) return out;
            JSONArray arr = new JSONArray(new String(buf, 0, n, UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Entry e = new Entry();
                e.key = o.optString("key", "").trim();
                e.content = o.optString("content", "").trim();
                e.category = o.optString("category", "general").trim();
                e.updatedAt = o.optLong("updated_at", 0);
                if (!e.key.isEmpty() && !e.content.isEmpty()) out.add(e);
            }
        } catch (Exception ignored) {}
        out.sort((a, b) -> Long.compare(b.updatedAt, a.updatedAt));
        return out;
    }

    private static synchronized void saveAll(Context ctx, List<Entry> list) {
        try {
            JSONArray arr = new JSONArray();
            StringBuilder md = new StringBuilder("# Orbit Persistent Memory (MEMORY.md)\n\n");
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
            for (Entry e : list) {
                JSONObject o = new JSONObject();
                o.put("key", e.key);
                o.put("content", e.content);
                o.put("category", e.category);
                o.put("updated_at", e.updatedAt);
                arr.put(o);
                md.append("- **").append(e.key).append("** [").append(e.category).append(", ")
                  .append(fmt.format(new Date(e.updatedAt))).append("]: ").append(e.content).append("\n");
            }
            try (FileOutputStream fos = new FileOutputStream(jsonFile(ctx))) {
                fos.write(arr.toString(2).getBytes(UTF_8));
            }
            try (FileOutputStream fos = new FileOutputStream(memoryMdFile(ctx))) {
                fos.write(md.toString().getBytes(UTF_8));
            }
        } catch (Exception ignored) {}
    }

    public static synchronized String save(Context ctx, String key, String content, String category) {
        if (key == null || key.trim().isEmpty()) key = "note_" + (System.currentTimeMillis() % 10000);
        if (content == null || content.trim().isEmpty()) return "Missing memory content";
        if (category == null || category.trim().isEmpty()) category = "general";
        List<Entry> list = loadAll(ctx);
        String cleanKey = key.trim().toLowerCase(Locale.US).replaceAll("[^a-z0-9._-]", "_");
        list.removeIf(x -> x.key.equalsIgnoreCase(cleanKey));
        Entry e = new Entry();
        e.key = cleanKey;
        e.content = content.trim();
        e.category = category.trim();
        e.updatedAt = System.currentTimeMillis();
        list.add(0, e);
        saveAll(ctx, list);
        return "Saved memory [" + cleanKey + "]";
    }

    public static synchronized String delete(Context ctx, String key) {
        if (key == null || key.trim().isEmpty()) return "Missing memory key";
        List<Entry> list = loadAll(ctx);
        boolean removed = list.removeIf(x -> x.key.equalsIgnoreCase(key.trim()));
        if (!removed) return "Memory not found: " + key;
        saveAll(ctx, list);
        return "Deleted memory [" + key.trim() + "]";
    }

    public static synchronized String search(Context ctx, String query) {
        List<Entry> list = loadAll(ctx);
        if (list.isEmpty()) return "No saved memories yet.";
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        int cnt = 0;
        for (Entry e : list) {
            if (!q.isEmpty() && !e.key.toLowerCase(Locale.US).contains(q)
                && !e.content.toLowerCase(Locale.US).contains(q)
                && !e.category.toLowerCase(Locale.US).contains(q)) continue;
            sb.append("- [").append(e.key).append("] (").append(e.category).append("): ").append(e.content).append("\n");
            if (++cnt >= 15) break;
        }
        return cnt == 0 ? ("No memories matching \"" + query + "\"") : sb.toString().trim();
    }

    public static String promptBlock(Context ctx, int maxItems) {
        List<Entry> list = loadAll(ctx);
        if (list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("\n## Persistent User Memory (MEMORY.md)\n");
        for (int i = 0; i < Math.min(maxItems, list.size()); i++) {
            Entry e = list.get(i);
            sb.append("- ").append(e.key).append(": ").append(e.content).append("\n");
        }
        return sb.toString();
    }
}
