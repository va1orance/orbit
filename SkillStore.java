package local.orbit;

import android.content.Context;
import java.io.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Hermes Agent / OpenClaw-style Modular Skills System (skills/<slug>/SKILL.md).
 * Progressive disclosure: Orbit sees skill names + descriptions in system prompt,
 * reads full SKILL.md on demand via skill_read, and can author new skills via skill_create.
 */
public class SkillStore {
    public static class Skill {
        public String slug;
        public String name;
        public String description;
        public String body;
        public File file;
    }

    public static File skillsDir(Context ctx) {
        File ext = ctx.getExternalFilesDir("skills");
        File d = ext != null ? ext : new File(ctx.getFilesDir(), "skills");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static void ensureDefaults(Context ctx) {
        File d = skillsDir(ctx);
        File marker = new File(d, ".seeded_v3");
        if (marker.exists()) return;
        seed(ctx, "deep-research", "Deep Web Research",
            "Multi-step web search + full-page Markdown reading (Jina/Firecrawl) to answer factual, current, or technical questions with sources.",
            "# Deep Research Skill\n1. Run `web_search` with a focused query.\n2. Pick the 1-2 best URLs from the results and call `web_fetch` to read the full page as Markdown.\n3. Cross-check key numbers/dates and synthesize a crisp, cited answer.\n4. Offer to save key takeaways via `memory_save` or `file_write` if useful.");
        seed(ctx, "morning-briefing", "Morning Briefing",
            "Generates a spoken daily briefing with current time, device battery, local weather, and top headlines.",
            "# Morning Briefing Skill\n1. Call `get_device_state` to check current date, time, and battery.\n2. Call `web_search` for current local weather (check MEMORY.md for user's city if saved) and top tech/world headlines.\n3. Call `list_schedules` to mention upcoming scheduled tasks.\n4. Present a tight, natural 4-6 sentence spoken briefing.");
        seed(ctx, "music-dj", "Music & Media DJ",
            "Controls Spotify Liked Songs, specific tracks/artists, playback state, and volume cleanly.",
            "# Music DJ Skill\n- For Liked Songs / likes list / favorites: ALWAYS call `play_music` with `{\"query\":\"liked songs\"}`.\n- For a specific song/artist: call `play_music` with `{\"query\":\"<song or artist>\"}`.\n- For pause/skip/next/previous: call `media_control`.\n- Never use `web_search` to play music.");
        seed(ctx, "app-navigator", "Vision App Navigator",
            "Uses live screenshots + (x,y) UI tree to navigate any Android app (YouTube, Spotify, Settings, Messages) step by step.",
            "# Vision App Navigator Skill\n1. Open the target app with `open_app` and append `[[CONTINUE]]`.\n2. Inspect the attached live screenshot and `(x,y)` coordinates.\n3. Use `ui_click(text)` or `ui_tap(x,y)` or `ui_swipe(direction)` to progress. Never repeat the exact same failed action twice.\n4. Stop omitting `[[CONTINUE]]` once the goal is visibly complete.");
        seed(ctx, "quick-capture", "Quick Capture & Workspace",
            "Saves notes, research reports, or clipboard snippets to persistent memory or workspace markdown files.",
            "# Quick Capture Skill\n- For durable personal facts/preferences: call `memory_save(key, content, category)`.\n- For longer notes, lists, or reports: call `file_write(path, content)` in the Orbit workspace.\n- To read/write the Android clipboard: use `clipboard_read` or `clipboard_write`.");
        seed(ctx, "smart-scheduler", "Autonomous Scheduler",
            "Creates one-shot or recurring autonomous reminders and briefings via Orbit's AlarmManager cron engine.",
            "# Smart Scheduler Skill\n- Use `schedule_task(title, prompt, delay_minutes, repeat_minutes)` to schedule future notifications or autonomous agent runs.\n- Use `list_schedules` to inspect active jobs and `cancel_schedule(id)` to remove them.");
        try { marker.createNewFile(); } catch (Exception ignored) {}
    }

    private static void seed(Context ctx, String slug, String name, String desc, String body) {
        File f = new File(new File(skillsDir(ctx), slug), "SKILL.md");
        if (!f.exists()) create(ctx, slug, name, desc, body);
    }

    public static String create(Context ctx, String slug, String name, String description, String instructions) {
        String clean = (slug == null || slug.trim().isEmpty() ? name : slug)
            .toLowerCase(Locale.US).replaceAll("[^a-z0-9_-]", "-").replaceAll("-+", "-");
        if (clean.isEmpty()) clean = "skill-" + (System.currentTimeMillis() % 10000);
        if (name == null || name.trim().isEmpty()) name = clean;
        if (description == null) description = "";
        if (instructions == null) instructions = "";
        File dir = new File(skillsDir(ctx), clean);
        dir.mkdirs();
        File f = new File(dir, "SKILL.md");
        String md = "---\nname: " + name.trim() + "\ndescription: " + description.trim() + "\n---\n\n" + instructions.trim() + "\n";
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(md.getBytes(UTF_8));
            return "Saved skill '" + clean + "' (SKILL.md)";
        } catch (Exception ex) {
            return "Skill save failed: " + ex.getMessage();
        }
    }

    public static String delete(Context ctx, String slug) {
        if (slug == null || slug.trim().isEmpty()) return "Missing skill name";
        File dir = new File(skillsDir(ctx), slug.trim());
        File f = new File(dir, "SKILL.md");
        if (!f.exists()) return "Skill not found: " + slug;
        f.delete();
        dir.delete();
        return "Deleted skill '" + slug.trim() + "'";
    }

    public static List<Skill> listAll(Context ctx) {
        ensureDefaults(ctx);
        List<Skill> out = new ArrayList<>();
        File[] dirs = skillsDir(ctx).listFiles(File::isDirectory);
        if (dirs == null) return out;
        Arrays.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File sub : dirs) {
            File f = new File(sub, "SKILL.md");
            if (!f.exists()) continue;
            Skill s = parseSkill(sub.getName(), f);
            if (s != null) out.add(s);
        }
        return out;
    }

    public static String read(Context ctx, String slugOrName) {
        if (slugOrName == null || slugOrName.trim().isEmpty()) return "Missing skill name";
        String q = slugOrName.trim().toLowerCase(Locale.US);
        for (Skill s : listAll(ctx)) {
            if (s.slug.equalsIgnoreCase(q) || s.name.toLowerCase(Locale.US).contains(q)) {
                return "[Skill: " + s.name + " (" + s.slug + ")]\n" + s.body;
            }
        }
        return "Skill not found: " + slugOrName;
    }

    private static Skill parseSkill(String slug, File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 16000)];
            int n = in.read(buf);
            if (n <= 0) return null;
            String raw = new String(buf, 0, n, UTF_8);
            Skill s = new Skill();
            s.slug = slug;
            s.name = slug;
            s.description = "";
            s.body = raw;
            s.file = f;
            if (raw.startsWith("---")) {
                int end = raw.indexOf("\n---", 3);
                if (end > 0) {
                    String fm = raw.substring(3, end);
                    for (String line : fm.split("\n")) {
                        if (line.startsWith("name:")) s.name = line.substring(5).trim();
                        else if (line.startsWith("description:")) s.description = line.substring(12).trim();
                    }
                    s.body = raw.substring(end + 4).trim();
                }
            }
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    public static String promptBlock(Context ctx) {
        List<Skill> list = listAll(ctx);
        if (list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("\n## Installed Agent Skills (call `skill_read` to load full instructions)\n");
        for (Skill s : list) {
            sb.append("- `").append(s.slug).append("`: ").append(s.description).append("\n");
        }
        return sb.toString();
    }
}
