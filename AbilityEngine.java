package local.orbit;

import android.app.SearchManager;
import android.content.*;
import android.content.pm.*;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.view.KeyEvent;
import org.json.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public class AbilityEngine {
    private static boolean torchOn = false;

    public static class Ability {
        public String name = "";
        public String description = "";
        public String kind = "intent"; // intent | tasker_task | tasker_xml
        public String action = "";
        public String uri = "";
        public String pkg = "";
        public String taskName = "";
        public String xmlPath = "";
        public JSONArray steps = new JSONArray();

        public JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("name", name);
            o.put("description", description);
            o.put("kind", kind);
            o.put("action", action);
            o.put("uri", uri);
            o.put("pkg", pkg);
            o.put("task_name", taskName);
            o.put("xml_path", xmlPath);
            o.put("steps", steps);
            return o;
        }

        public static Ability fromJson(JSONObject o) {
            Ability a = new Ability();
            a.name = o.optString("name", "").trim();
            a.description = o.optString("description", "").trim();
            a.kind = o.optString("kind", "intent").trim();
            a.action = o.optString("action", "").trim();
            a.uri = o.optString("uri", "").trim();
            a.pkg = o.optString("pkg", "").trim();
            a.taskName = o.optString("task_name", a.name).trim();
            a.xmlPath = o.optString("xml_path", "").trim();
            a.steps = o.optJSONArray("steps");
            if (a.steps == null) a.steps = new JSONArray();
            return a;
        }
    }

    public static class ParsedAction {
        public Ability created;
        public String runName;
        public String par1 = "";
        public String par2 = "";
        public String toolName;
        public JSONObject toolArgs;
        public String toolResult = "";
        public List<String> toolResults = new ArrayList<>();
        public boolean needsFollowUp = false;
        public String observation = "";
        public String screenshotBase64 = null;
        public String actionSig = "";
        public String error = "";
    }

    private static File storeFile(Context ctx) {
        return new File(ctx.getFilesDir(), "abilities.json");
    }

    public static File agentMdFile(Context ctx) {
        File ext = ctx.getExternalFilesDir(null);
        return new File(ext != null ? ext : ctx.getFilesDir(), "AGENT.md");
    }

    public static List<Ability> loadAll(Context ctx) {
        List<Ability> out = new ArrayList<>();
        File f = storeFile(ctx);
        if (!f.exists()) return out;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] data = new byte[(int) f.length()];
            int n = in.read(data);
            if (n <= 0) return out;
            JSONArray arr = new JSONArray(new String(data, 0, n, UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                Ability a = Ability.fromJson(arr.getJSONObject(i));
                if (!a.name.isEmpty()) out.add(a);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static void saveAll(Context ctx, List<Ability> list) {
        try {
            JSONArray arr = new JSONArray();
            for (Ability a : list) arr.put(a.toJson());
            try (FileOutputStream out = new FileOutputStream(storeFile(ctx))) {
                out.write(arr.toString(2).getBytes(UTF_8));
            }
            syncAgentMd(ctx);
        } catch (Exception ignored) {}
    }

    public static Ability find(Context ctx, String name) {
        for (Ability a : loadAll(ctx)) {
            if (a.name.equalsIgnoreCase(name)) return a;
        }
        return null;
    }

    public static void upsert(Context ctx, Ability a) {
        List<Ability> list = loadAll(ctx);
        list.removeIf(x -> x.name.equalsIgnoreCase(a.name));
        list.add(a);
        saveAll(ctx, list);
    }

    public static void remove(Context ctx, String name) {
        List<Ability> list = loadAll(ctx);
        list.removeIf(x -> x.name.equalsIgnoreCase(name));
        saveAll(ctx, list);
    }

    public static Map<String, String> installedApps(Context ctx) {
        Map<String, String> map = new LinkedHashMap<>();
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(main, 0);
            list.sort((a, b) -> a.loadLabel(pm).toString().compareToIgnoreCase(b.loadLabel(pm).toString()));
            for (ResolveInfo ri : list) {
                String label = ri.loadLabel(pm).toString().trim();
                String pkg = ri.activityInfo.packageName;
                if (!label.isEmpty() && !pkg.equals("local.orbit") && !map.containsKey(label)) {
                    map.put(label, pkg);
                }
            }
        } catch (Exception ignored) {}
        return map;
    }

    /** Generates or refreshes AGENT.md so the model always has an up-to-date Hermes/OpenClaw phone agent reference. */
    public static void syncAgentMd(Context ctx) {
        SkillStore.ensureDefaults(ctx);
        File f = agentMdFile(ctx);
        StringBuilder md = new StringBuilder();
        md.append("# Orbit Mobile Agent OS Playbook (AGENT.md — v3.0)\n\n");
        md.append("You are Orbit, a Hermes/OpenClaw-class autonomous personal AI agent running on Xiaomi 14 Pro (HyperOS).\n");
        md.append("Current local time: ").append(new SimpleDateFormat("EEE, MMM d yyyy HH:mm", Locale.US).format(new Date())).append("\n\n");
        md.append("## Built-in Agent Tools (`[[TOOL]]...[[/TOOL]]`)\n");
        md.append("Invoke any tool by outputting:\n");
        md.append("```json\n[[TOOL]]\n{\"tool\":\"<name>\", ...args}\n[[/TOOL]]\n```\n");
        md.append("### Web, Browser & APIs (Results automatically feed back to you!)\n");
        md.append("- `web_search`: `{\"tool\":\"web_search\",\"query\":\"latest Snapdragon 8 Elite benchmarks\",\"limit\":5}` (returns real search results + URLs + snippets via Firecrawl / SearXNG / DuckDuckGo)\n");
        md.append("- `web_fetch`: `{\"tool\":\"web_fetch\",\"url\":\"https://example.com\"}` (fetches any webpage as clean Markdown via Firecrawl / Crawl4AI / Jina Reader)\n");
        md.append("- `browser_open`: `{\"tool\":\"browser_open\",\"url\":\"https://example.com\"}` (opens a webpage visibly for the user)\n");
        md.append("- `http_request`: `{\"tool\":\"http_request\",\"method\":\"GET|POST\",\"url\":\"...\",\"headers\":{},\"body\":\"\"}` (calls REST/JSON APIs)\n");
        md.append("### Persistent Memory & Skills (Hermes / OpenClaw)\n");
        md.append("- `memory_save`: `{\"tool\":\"memory_save\",\"key\":\"home_city\",\"content\":\"San Diego, CA\",\"category\":\"user\"}`\n");
        md.append("- `memory_search`: `{\"tool\":\"memory_search\",\"query\":\"city\"}`\n");
        md.append("- `memory_delete`: `{\"tool\":\"memory_delete\",\"key\":\"home_city\"}`\n");
        md.append("- `skill_list`: `{\"tool\":\"skill_list\"}`\n");
        md.append("- `skill_read`: `{\"tool\":\"skill_read\",\"name\":\"deep-research\"}` (loads full SKILL.md playbook)\n");
        md.append("- `skill_create`: `{\"tool\":\"skill_create\",\"slug\":\"my-skill\",\"name\":\"My Skill\",\"description\":\"...\",\"instructions\":\"...\"}`\n");
        md.append("- `skill_delete`: `{\"tool\":\"skill_delete\",\"name\":\"my-skill\"}`\n");
        md.append("### Scheduling, Workspace, Clipboard & Device Intelligence\n");
        md.append("- `schedule_task`: `{\"tool\":\"schedule_task\",\"title\":\"Morning Brief\",\"prompt\":\"Give me my morning briefing\",\"delay_minutes\":60,\"repeat_minutes\":0}`\n");
        md.append("- `list_schedules`: `{\"tool\":\"list_schedules\"}`  |  `cancel_schedule`: `{\"tool\":\"cancel_schedule\",\"id\":\"job_123\"}`\n");
        md.append("- `file_write`: `{\"tool\":\"file_write\",\"path\":\"notes/todo.md\",\"content\":\"...\"}`  |  `file_read`: `{\"tool\":\"file_read\",\"path\":\"notes/todo.md\"}`  |  `file_list`: `{\"tool\":\"file_list\"}`\n");
        md.append("- `clipboard_read`: `{\"tool\":\"clipboard_read\"}`  |  `clipboard_write`: `{\"tool\":\"clipboard_write\",\"text\":\"...\"}`\n");
        md.append("- `get_device_state`: `{\"tool\":\"get_device_state\"}` (battery %, charging, Bluetooth headset, volume, time, foreground app)\n");
        md.append("- `calculate`: `{\"tool\":\"calculate\",\"expr\":\"(42 * 1.085) + 15\"}` (exact math evaluator)\n");
        md.append("### Phone Control & Vision UI Automation\n");
        md.append("- `play_music`: `{\"tool\":\"play_music\",\"query\":\"liked songs\"}` (plays Spotify Liked Songs directly) or `{\"tool\":\"play_music\",\"query\":\"song or artist\"}` (NEVER use `web_search` to play music!)\n");
        md.append("- `media_control`: `{\"tool\":\"media_control\",\"cmd\":\"play|pause|toggle|next|previous\"}`\n");
        md.append("- `set_volume`: `{\"tool\":\"set_volume\",\"level\":50}` (0-100, or `\"cmd\":\"up|down|mute\"`)\n");
        md.append("- `set_timer`: `{\"tool\":\"set_timer\",\"seconds\":300,\"label\":\"Pasta\"}`  |  `set_alarm`: `{\"tool\":\"set_alarm\",\"hour\":7,\"minute\":30,\"label\":\"Wake up\"}`\n");
        md.append("- `navigate`: `{\"tool\":\"navigate\",\"destination\":\"UCSD Geisel Library\"}`  |  `open_app`: `{\"tool\":\"open_app\",\"app\":\"Spotify\"}`  |  `list_apps`: `{\"tool\":\"list_apps\",\"filter\":\"\"}`\n");
        md.append("- `flashlight`: `{\"tool\":\"flashlight\",\"state\":\"on|off|toggle\"}`  |  `send_sms`: `{\"tool\":\"send_sms\",\"to\":\"...\",\"body\":\"...\"}`  |  `call`: `{\"tool\":\"call\",\"number\":\"...\"}`  |  `calendar_event`: `{\"tool\":\"calendar_event\",\"title\":\"...\",\"description\":\"...\"}`\n");
        md.append("- `see_screen` / `read_screen`: `{\"tool\":\"see_screen\"}` (captures LIVE SCREENSHOT + `(x,y)` UI tree)\n");
        md.append("- `ui_click`: `{\"tool\":\"ui_click\",\"text\":\"Play\"}`  |  `ui_tap`: `{\"tool\":\"ui_tap\",\"x\":720,\"y\":1450}`  |  `ui_type`: `{\"tool\":\"ui_type\",\"text\":\"...\",\"target\":\"...\"}`  |  `ui_swipe`: `{\"tool\":\"ui_swipe\",\"direction\":\"up|down|left|right\"}`  |  `ui_global`: `{\"tool\":\"ui_global\",\"action\":\"home|back|recents|notifications|quick_settings|lock_screen|screenshot\"}`  |  `wait`: `{\"tool\":\"wait\",\"ms\":800}`\n\n");

        md.append("## Autonomous Multi-Step Execution (up to 10 steps)\n");
        md.append("- Information tools (`web_search`, `web_fetch`, `http_request`, `memory_search`, `skill_read`, `file_read`, `get_device_state`, `calculate`, `clipboard_read`, `list_schedules`) automatically feed their results back to you so you can reason and synthesize a final answer.\n");
        md.append("- For UI automation, end a turn with `[[CONTINUE]]` (or call `see_screen`) to receive a live screenshot + `(x,y)` coordinates. NEVER repeat the exact same failed action twice.\n");
        md.append("- Once the user's goal is fully satisfied, omit `[[CONTINUE]]` and reply concisely.\n\n");

        md.append("## Self-Extending Native Orbit Macros (`[[CREATE_ABILITY]]`)\n");
        md.append("Create reusable native macros with `[[CREATE_ABILITY]]{\"name\":\"...\",\"description\":\"...\",\"kind\":\"macro\",\"steps\":[...]}[[/CREATE_ABILITY]]` (step types: `launch_app`, `wait`, `wait_for_text`, `click_text`, `click_id`, `type_text`, `tap`, `swipe`, `global`, `url`, `toast`) and run with `[[RUN_ABILITY]]{\"name\":\"...\"}[[/RUN_ABILITY]]`.\n");

        md.append(MemoryStore.promptBlock(ctx, 20));
        md.append(SkillStore.promptBlock(ctx));

        List<Ability> saved = loadAll(ctx);
        md.append("\n## Saved Custom Macros (").append(saved.size()).append(")\n");
        if (saved.isEmpty()) md.append("- *(none yet)*\n");
        else for (Ability a : saved) {
            md.append("- `").append(a.name).append("` (").append(a.kind).append("): ").append(a.description).append("\n");
        }

        md.append("\n## Key Installed Apps\n");
        Map<String, String> apps = installedApps(ctx);
        int count = 0;
        for (Map.Entry<String, String> e : apps.entrySet()) {
            if (count++ >= 36) break;
            md.append("- ").append(e.getKey()).append(": `").append(e.getValue()).append("`\n");
        }

        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(md.toString().getBytes(UTF_8));
        } catch (Exception ignored) {}
    }

    public static String readAgentMd(Context ctx) {
        File f = agentMdFile(ctx);
        if (!f.exists()) syncAgentMd(ctx);
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] data = new byte[(int) Math.min(f.length(), 16000)];
            int n = in.read(data);
            return n > 0 ? new String(data, 0, n, UTF_8) : "";
        } catch (Exception ex) {
            return "";
        }
    }

    public static String systemPrompt(Context ctx, boolean compact) {
        if (!compact) {
            syncAgentMd(ctx);
            String full = readAgentMd(ctx);
            if (!full.isEmpty()) return full + "\nKeep replies concise, friendly, and directly helpful.";
        }
        // Compact prompt for fast on-device Hexagon NPU models (Qwen3.5-2B / 4B)
        StringBuilder sb = new StringBuilder();
        sb.append("You are Orbit, an Android voice & phone-control agent. For normal conversation or general knowledge, reply directly in plain text WITHOUT tools. ONLY call tool(s) using [[TOOL]]{\"tool\":\"...\",...}[[/TOOL]] when the user asks to control the phone, search the web, save memory, or inspect device state. Append [[CONTINUE]] after opening an app/UI action to inspect the screen and continue.\n")
          .append("IMPORTANT: For Liked Songs / likes list / favorites, call [[TOOL]]{\"tool\":\"play_music\",\"query\":\"liked songs\"}[[/TOOL]] directly. For a specific song/artist, call [[TOOL]]{\"tool\":\"play_music\",\"query\":\"<song>\"}[[/TOOL]]. NEVER use web_search to play music!\n")
          .append("Tools: play_music(query), media_control(cmd:play|pause|toggle|next|previous), set_volume(level|cmd), ")
          .append("set_timer(seconds,label), set_alarm(hour,minute,label), navigate(destination), open_app(app), list_apps(filter), ")
          .append("flashlight(state:on|off|toggle), send_sms(to,body), call(number), calendar_event(title,description), ")
          .append("web_search(query), web_fetch(url), browser_open(url), memory_save(key,content), memory_search(query), ")
          .append("schedule_task(title,prompt,delay_minutes), get_device_state(), calculate(expr), clipboard_read(), clipboard_write(text), ")
          .append("ui_click(text|id), ui_type(text,target), ui_swipe(direction), ui_global(action), wait(ms), read_screen().\n");
        String mem = MemoryStore.promptBlock(ctx, 6);
        if (!mem.isEmpty()) sb.append(mem);
        // Include key installed apps so the local model knows what is actually on the phone
        Map<String, String> apps = installedApps(ctx);
        if (!apps.isEmpty()) {
            sb.append("Installed apps: ");
            int n = 0;
            for (String appName : apps.keySet()) {
                if (n > 0) sb.append(", ");
                sb.append(appName);
                if (++n >= 28) break;
            }
            sb.append(".\n");
        }
        sb.append("Examples:\nUser: Set a 2 minute timer\nAssistant: [[TOOL]]{\"tool\":\"set_timer\",\"seconds\":120,\"label\":\"Timer\"}[[/TOOL]] Timer set for 2 minutes.\n")
          .append("User: Play a song from my liked songs in Spotify\nAssistant: [[TOOL]]{\"tool\":\"open_app\",\"app\":\"Spotify\"}[[/TOOL]] [[CONTINUE]]\n");
        List<Ability> list = loadAll(ctx);
        if (!list.isEmpty()) {
            sb.append("Saved abilities ([[RUN_ABILITY]]{\"name\":\"...\"}[[/RUN_ABILITY]]): ");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(list.get(i).name);
            }
            sb.append(".\n");
        }
        sb.append("Reply concisely.");
        return sb.toString();
    }

    private static String extractBlock(String text, String startTag, String endTag) {
        int s = text.indexOf(startTag);
        if (s < 0) return null;
        s += startTag.length();
        int e = text.indexOf(endTag, s);
        if (e < 0 && endTag.startsWith("[[/")) {
            // Tolerate single-bracket closing tag like [/TOOL] occasionally emitted by small models
            e = text.indexOf(endTag.substring(1, endTag.length() - 1), s);
        }
        if (e < 0) return null;
        String block = text.substring(s, e).trim();
        if (block.startsWith("```")) {
            int nl = block.indexOf('\n');
            if (nl > 0) block = block.substring(nl + 1);
            int fence = block.lastIndexOf("```");
            if (fence > 0) block = block.substring(0, fence);
        }
        return block.trim();
    }

    private static List<String> extractAllBlocks(String text, String startTag, String endTag) {
        List<String> out = new ArrayList<>();
        int pos = 0;
        String altEnd = endTag.startsWith("[[/") ? endTag.substring(1, endTag.length() - 1) : null;
        while (pos < text.length()) {
            int s = text.indexOf(startTag, pos);
            if (s < 0) break;
            s += startTag.length();
            int e = text.indexOf(endTag, s);
            int endLen = endTag.length();
            if (e < 0 && altEnd != null) {
                e = text.indexOf(altEnd, s);
                endLen = altEnd.length();
            }
            if (e < 0) break;
            String block = text.substring(s, e).trim();
            if (block.startsWith("```")) {
                int nl = block.indexOf('\n');
                if (nl > 0) block = block.substring(nl + 1);
                int fence = block.lastIndexOf("```");
                if (fence > 0) block = block.substring(0, fence);
            }
            out.add(block.trim());
            pos = e + endLen;
        }
        return out;
    }

    public static String stripBlocks(String text) {
        String out = text.replaceAll("(?s)```[a-zA-Z]*\\s*\\[\\[(?:TOOL|CREATE_ABILITY|RUN_ABILITY)\\]\\].*?\\[{1,2}/(?:TOOL|CREATE_ABILITY|RUN_ABILITY)\\]{1,2}\\s*```", "");
        out = out.replaceAll("(?s)\\[\\[TOOL\\]\\].*?\\[{1,2}/TOOL\\]{1,2}", "");
        out = out.replaceAll("(?s)\\[\\[CREATE_ABILITY\\]\\].*?\\[{1,2}/CREATE_ABILITY\\]{1,2}", "");
        out = out.replaceAll("(?s)\\[\\[RUN_ABILITY\\]\\].*?\\[{1,2}/RUN_ABILITY\\]{1,2}", "");
        out = out.replaceAll("(?s)```[a-zA-Z]*\\s*```", "");
        out = out.replace("[[CONTINUE]]", "");
        return out.replaceAll("\\n{3,}", "\n\n").trim();
    }

    public static ParsedAction parseAndSave(Context ctx, String reply) {
        ParsedAction res = new ParsedAction();
        boolean wantsContinue = reply.contains("[[CONTINUE]]");
        boolean calledReadScreen = false;
        boolean calledInfoTool = false;
        boolean touchedUi = false;
        StringBuilder obs = new StringBuilder();

        List<String> toolBlocks = extractAllBlocks(reply, "[[TOOL]]", "[[/TOOL]]");
        for (int i = 0; i < toolBlocks.size(); i++) {
            String toolJson = toolBlocks.get(i);
            try {
                JSONObject o = new JSONObject(toolJson);
                String tname = o.optString("tool", "").trim().toLowerCase(Locale.US);
                if (tname.isEmpty()) continue;
                res.toolName = tname;
                res.toolArgs = o;
                String tr = executeBuiltIn(ctx, tname, o);
                String badgeStr = tr.length() > 140 ? (tr.substring(0, 137) + "…") : tr;
                res.toolResults.add(tname + ": " + badgeStr.replace("\n", " "));
                res.actionSig += tname + ":" + o.toString() + ";";
                obs.append("### Tool result: ").append(tname).append("\n").append(tr).append("\n\n");
                if ("read_screen".equals(tname) || "see_screen".equals(tname)) calledReadScreen = true;
                if ("web_search".equals(tname) || "web_fetch".equals(tname) || "browse_url".equals(tname)
                    || "http_request".equals(tname) || "memory_search".equals(tname)
                    || "skill_list".equals(tname) || "skill_read".equals(tname)
                    || "file_read".equals(tname) || "file_list".equals(tname)
                    || "clipboard_read".equals(tname) || "get_device_state".equals(tname)
                    || "calculate".equals(tname) || "list_apps".equals(tname) || "list_schedules".equals(tname)) {
                    calledInfoTool = true;
                }
                if ("open_app".equals(tname) || "ui_click".equals(tname) || "ui_tap".equals(tname)
                    || "ui_type".equals(tname) || "ui_swipe".equals(tname) || "ui_global".equals(tname)) {
                    touchedUi = true;
                    if (i + 1 < toolBlocks.size()) {
                        try { Thread.sleep(500); } catch (InterruptedException ignored) {}
                    }
                }
            } catch (Exception ex) {
                String em = "Invalid tool JSON: " + ex.getMessage();
                res.error = em;
                res.toolResults.add(em);
                obs.append("- error: ").append(em).append("\n");
            }
        }
        if (!res.toolResults.isEmpty()) {
            res.toolResult = String.join("  ·  ", res.toolResults);
        }
        if (calledReadScreen || wantsContinue || calledInfoTool) {
            res.needsFollowUp = true;
            if ((calledReadScreen || wantsContinue) && OrbitAutomationService.isRunning()) {
                if (touchedUi) {
                    try { Thread.sleep(1300); } catch (InterruptedException ignored) {}
                }
                if (!calledReadScreen) {
                    obs.append("\n[Live Screen UI Tree (1440x3200)]\n").append(OrbitAutomationService.readScreen(55)).append("\n");
                }
                res.screenshotBase64 = OrbitAutomationService.captureScreenBase64();
            }
            res.observation = obs.toString().trim();
        }
        String createJson = extractBlock(reply, "[[CREATE_ABILITY]]", "[[/CREATE_ABILITY]]");
        if (createJson != null) {
            try {
                Ability a = Ability.fromJson(new JSONObject(createJson));
                if (a.name.isEmpty()) a.name = "ability_" + (System.currentTimeMillis() % 10000);
                if (a.kind.isEmpty() || "tasker_xml".equals(a.kind) || "tasker_task".equals(a.kind)) {
                    a.kind = a.steps.length() > 0 ? "macro" : "intent";
                }
                upsert(ctx, a);
                res.created = a;
            } catch (Exception ex) {
                res.error = "Invalid ability JSON: " + ex.getMessage();
            }
        }
        String runJson = extractBlock(reply, "[[RUN_ABILITY]]", "[[/RUN_ABILITY]]");
        if (runJson != null) {
            try {
                JSONObject o = new JSONObject(runJson);
                res.runName = o.optString("name", "").trim();
                res.par1 = o.optString("par1", "");
                res.par2 = o.optString("par2", "");
            } catch (Exception ex) {
                res.error = "Invalid run JSON: " + ex.getMessage();
            }
        }
        return res;
    }

    public static String executeBuiltIn(Context ctx, String tool, JSONObject args) {
        try {
            switch (tool) {
                case "play_music":
                case "play_song": {
                    String q = args.optString("query", args.optString("song", "")).trim();
                    if (q.isEmpty()) return dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "Toggled music playback");
                    String low = q.toLowerCase(Locale.US);
                    if (low.contains("liked") || low.contains("likes") || low.contains("like list")
                        || low.contains("favorite") || low.contains("saved") || low.contains("my library")
                        || low.contains("my music") || low.contains("my songs") || low.contains("my playlist")) {
                        // Open Spotify Liked Songs directly and tap the exact "Play playlist" button!
                        Intent li = new Intent(Intent.ACTION_VIEW, Uri.parse("spotify:collection:tracks"));
                        li.setPackage("com.spotify.music");
                        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        try {
                            ctx.startActivity(li);
                            if (OrbitAutomationService.isRunning()) {
                                Thread.sleep(1300);
                                boolean clicked = OrbitAutomationService.clickMatch("Play playlist", false, 2500);
                                if (!clicked) clicked = OrbitAutomationService.clickMatch("Shuffle", false, 1200);
                                if (!clicked) dispatchMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY, "Play");
                            }
                            return "Playing Spotify Liked Songs";
                        } catch (Exception ignored) {
                            openApp(ctx, "Spotify");
                            return "Opened Spotify (navigate to Your Library -> Liked Songs)";
                        }
                    }
                    Intent i = new Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH);
                    i.putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*");
                    i.putExtra(SearchManager.QUERY, q);
                    i.setPackage("com.spotify.music");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        ctx.startActivity(i);
                        return "Playing \"" + q + "\" on Spotify";
                    } catch (Exception ex) {
                        i.setPackage(null);
                        ctx.startActivity(i);
                        return "Playing \"" + q + "\"";
                    }
                }
                case "media_control": {
                    String cmd = args.optString("cmd", "toggle").toLowerCase(Locale.US);
                    int key = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
                    if (cmd.contains("next") || cmd.contains("skip")) key = KeyEvent.KEYCODE_MEDIA_NEXT;
                    else if (cmd.contains("prev") || cmd.contains("back")) key = KeyEvent.KEYCODE_MEDIA_PREVIOUS;
                    else if (cmd.equals("pause")) key = KeyEvent.KEYCODE_MEDIA_PAUSE;
                    else if (cmd.equals("play") || cmd.equals("resume")) key = KeyEvent.KEYCODE_MEDIA_PLAY;
                    return dispatchMediaKey(ctx, key, "Media: " + cmd);
                }
                case "set_volume": {
                    AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                    if (am == null) return "Audio service unavailable";
                    String cmd = args.optString("cmd", "").toLowerCase(Locale.US);
                    if (cmd.equals("up")) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); return "Volume up"; }
                    if (cmd.equals("down")) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); return "Volume down"; }
                    if (cmd.equals("mute")) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI); return "Muted media"; }
                    int pct = Math.max(0, Math.min(100, args.optInt("level", 50)));
                    int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(max * pct / 100f), AudioManager.FLAG_SHOW_UI);
                    return "Volume set to " + pct + "%";
                }
                case "set_timer": {
                    int sec = Math.max(1, args.optInt("seconds", 60));
                    String label = args.optString("label", "Orbit Timer");
                    Intent i = new Intent(AlarmClock.ACTION_SET_TIMER);
                    i.putExtra(AlarmClock.EXTRA_LENGTH, sec);
                    i.putExtra(AlarmClock.EXTRA_MESSAGE, label);
                    i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                    return "Timer set: " + sec + "s (" + label + ")";
                }
                case "set_alarm": {
                    int h = Math.max(0, Math.min(23, args.optInt("hour", 7)));
                    int m = Math.max(0, Math.min(59, args.optInt("minute", 0)));
                    String label = args.optString("label", "Orbit Alarm");
                    Intent i = new Intent(AlarmClock.ACTION_SET_ALARM);
                    i.putExtra(AlarmClock.EXTRA_HOUR, h);
                    i.putExtra(AlarmClock.EXTRA_MINUTES, m);
                    i.putExtra(AlarmClock.EXTRA_MESSAGE, label);
                    i.putExtra(AlarmClock.EXTRA_SKIP_UI, true);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                    return String.format(Locale.US, "Alarm set for %02d:%02d (%s)", h, m, label);
                }
                case "navigate": {
                    String dest = args.optString("destination", args.optString("query", "")).trim();
                    if (dest.isEmpty()) return "Missing destination";
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(dest)));
                    i.setPackage("com.google.android.apps.maps");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                    return "Navigating to " + dest;
                }
                case "open_app": {
                    return openApp(ctx, args.optString("app", args.optString("pkg", "")).trim());
                }
                case "flashlight": {
                    CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
                    if (cm == null) return "Camera service unavailable";
                    String st = args.optString("state", "toggle").toLowerCase(Locale.US);
                    boolean next = st.equals("on") ? true : (st.equals("off") ? false : !torchOn);
                    String camId = cm.getCameraIdList()[0];
                    cm.setTorchMode(camId, next);
                    torchOn = next;
                    return "Flashlight " + (next ? "ON" : "OFF");
                }
                case "send_sms": {
                    String to = args.optString("to", "").trim();
                    String body = args.optString("body", "").trim();
                    Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(to)));
                    i.putExtra("sms_body", body);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                    return "Opened SMS to " + to;
                }
                case "call": {
                    String num = args.optString("number", "").trim();
                    Intent i = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(num)));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                    return "Dialing " + num;
                }
                case "web_search": {
                    String q = args.optString("query", "").trim();
                    int lim = args.optInt("limit", 5);
                    return WebTools.search(ctx, q, lim);
                }
                case "web_fetch":
                case "browse_url":
                case "fetch_url": {
                    String url = args.optString("url", args.optString("uri", "")).trim();
                    int maxC = args.optInt("max_chars", 6000);
                    return WebTools.fetchUrl(ctx, url, maxC);
                }
                case "browser_open": {
                    String url = args.optString("url", args.optString("uri", "")).trim();
                    if (url.isEmpty()) return "Missing URL";
                    if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://" + url;
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                    return "Opened in browser: " + url;
                }
                case "http_request": {
                    return WebTools.httpRequest(
                        args.optString("method", "GET"),
                        args.optString("url", ""),
                        args.optJSONObject("headers"),
                        args.optString("body", ""));
                }
                case "memory_save": {
                    return MemoryStore.save(ctx, args.optString("key", ""), args.optString("content", ""), args.optString("category", "user"));
                }
                case "memory_search": {
                    return MemoryStore.search(ctx, args.optString("query", ""));
                }
                case "memory_delete": {
                    return MemoryStore.delete(ctx, args.optString("key", ""));
                }
                case "skill_list": {
                    List<SkillStore.Skill> sk = SkillStore.listAll(ctx);
                    if (sk.isEmpty()) return "No skills installed.";
                    StringBuilder sb = new StringBuilder("Installed skills (" + sk.size() + "):\n");
                    for (SkillStore.Skill s : sk) sb.append("- ").append(s.slug).append(": ").append(s.description).append("\n");
                    return sb.toString().trim();
                }
                case "skill_read": {
                    return SkillStore.read(ctx, args.optString("name", args.optString("slug", "")));
                }
                case "skill_create": {
                    return SkillStore.create(ctx,
                        args.optString("slug", ""),
                        args.optString("name", ""),
                        args.optString("description", ""),
                        args.optString("instructions", args.optString("body", "")));
                }
                case "skill_delete": {
                    return SkillStore.delete(ctx, args.optString("name", args.optString("slug", "")));
                }
                case "schedule_task": {
                    return ScheduleEngine.schedule(ctx,
                        args.optString("title", "Orbit Task"),
                        args.optString("prompt", ""),
                        args.optLong("delay_minutes", 5),
                        args.optLong("repeat_minutes", 0));
                }
                case "list_schedules": {
                    return ScheduleEngine.listSummary(ctx);
                }
                case "cancel_schedule": {
                    return ScheduleEngine.cancel(ctx, args.optString("id", ""));
                }
                case "file_write": {
                    return workspaceWrite(ctx, args.optString("path", ""), args.optString("content", ""));
                }
                case "file_read": {
                    return workspaceRead(ctx, args.optString("path", ""));
                }
                case "file_list": {
                    return workspaceList(ctx);
                }
                case "clipboard_read": {
                    return readClipboard(ctx);
                }
                case "clipboard_write": {
                    return writeClipboard(ctx, args.optString("text", ""));
                }
                case "get_device_state": {
                    return deviceStateSummary(ctx);
                }
                case "calculate": {
                    return evalMath(args.optString("expr", args.optString("expression", "")));
                }
                case "calendar_event": {
                    Intent i = new Intent(Intent.ACTION_INSERT);
                    i.setData(CalendarContract.Events.CONTENT_URI);
                    i.putExtra(CalendarContract.Events.TITLE, args.optString("title", "Orbit Event"));
                    i.putExtra(CalendarContract.Events.DESCRIPTION, args.optString("description", ""));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                    return "Opened calendar event";
                }
                case "ui_click": {
                    if (!OrbitAutomationService.isRunning()) return "Enable Orbit Native Automation in Accessibility Settings";
                    String id = args.optString("id", "").trim();
                    String txt = args.optString("text", "").trim();
                    boolean ok = !id.isEmpty() ? OrbitAutomationService.clickMatch(id, true, 3000) : OrbitAutomationService.clickMatch(txt, false, 3000);
                    return ok ? ("Clicked " + (!txt.isEmpty() ? txt : id)) : ("Could not find UI element: " + (!txt.isEmpty() ? txt : id));
                }
                case "ui_tap": {
                    if (!OrbitAutomationService.isRunning()) return "Enable Orbit Native Automation in Accessibility Settings";
                    float x = (float) args.optDouble("x", -1);
                    float y = (float) args.optDouble("y", -1);
                    if (x < 0 || y < 0) return "Missing x,y coordinates";
                    boolean ok = OrbitAutomationService.tapSync(x, y);
                    return ok ? ("Tapped (" + Math.round(x) + "," + Math.round(y) + ")") : "Tap failed";
                }
                case "ui_type": {
                    if (!OrbitAutomationService.isRunning()) return "Enable Orbit Native Automation in Accessibility Settings";
                    String txt = args.optString("text", "");
                    String target = args.optString("target", "");
                    boolean ok = OrbitAutomationService.typeText(txt, target, 3000);
                    return ok ? "Typed text" : "No editable input found";
                }
                case "ui_swipe": {
                    if (!OrbitAutomationService.isRunning()) return "Enable Orbit Native Automation in Accessibility Settings";
                    String dir = args.optString("direction", "up").trim().toLowerCase(Locale.US);
                    boolean ok;
                    switch (dir) {
                        case "down": ok = OrbitAutomationService.swipeSync(540, 600, 540, 1700, 320); break;
                        case "left": ok = OrbitAutomationService.swipeSync(900, 1200, 180, 1200, 280); break;
                        case "right": ok = OrbitAutomationService.swipeSync(180, 1200, 900, 1200, 280); break;
                        default: ok = OrbitAutomationService.swipeSync(540, 1700, 540, 600, 320); break;
                    }
                    return ok ? ("Swiped " + dir) : "Swipe failed";
                }
                case "wait": {
                    int ms = Math.min(Math.max(args.optInt("ms", 600), 100), 5000);
                    try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
                    return "Waited " + ms + " ms";
                }
                case "ui_global": {
                    if (!OrbitAutomationService.isRunning()) return "Enable Orbit Native Automation in Accessibility Settings";
                    String act = args.optString("action", "home");
                    return OrbitAutomationService.performGlobal(act) ? ("Ran global: " + act) : ("Unknown global action: " + act);
                }
                case "list_apps": {
                    String f = args.optString("filter", "").trim().toLowerCase(Locale.US);
                    StringBuilder sb = new StringBuilder();
                    int cnt = 0;
                    for (Map.Entry<String, String> e : installedApps(ctx).entrySet()) {
                        if (!f.isEmpty() && !e.getKey().toLowerCase(Locale.US).contains(f) && !e.getValue().toLowerCase(Locale.US).contains(f)) continue;
                        if (cnt > 0) sb.append(", ");
                        sb.append(e.getKey());
                        if (++cnt >= 40) break;
                    }
                    return cnt == 0 ? "No matching apps found" : ("Installed apps: " + sb);
                }
                case "see_screen":
                case "read_screen": {
                    return OrbitAutomationService.readScreen(55);
                }
                default:
                    return "Unknown built-in tool: " + tool;
            }
        } catch (Exception ex) {
            return "Tool error (" + tool + "): " + ex.getMessage();
        }
    }

    public static File workspaceDir(Context ctx) {
        File ext = ctx.getExternalFilesDir("workspace");
        File d = ext != null ? ext : new File(ctx.getFilesDir(), "workspace");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File safeWorkspaceFile(Context ctx, String relPath) throws IOException {
        if (relPath == null || relPath.trim().isEmpty()) throw new IOException("Missing file path");
        String clean = relPath.trim().replace("\\", "/");
        if (clean.startsWith("/")) clean = clean.substring(1);
        File root = workspaceDir(ctx).getCanonicalFile();
        File target = new File(root, clean).getCanonicalFile();
        if (!target.getPath().startsWith(root.getPath())) throw new IOException("Path outside Orbit workspace");
        return target;
    }

    private static String workspaceWrite(Context ctx, String relPath, String content) {
        try {
            File f = safeWorkspaceFile(ctx, relPath);
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            try (FileOutputStream fos = new FileOutputStream(f)) {
                fos.write((content != null ? content : "").getBytes(UTF_8));
            }
            return "Wrote " + f.length() + " bytes to workspace/" + relPath;
        } catch (Exception ex) {
            return "file_write failed: " + ex.getMessage();
        }
    }

    private static String workspaceRead(Context ctx, String relPath) {
        try {
            File f = safeWorkspaceFile(ctx, relPath);
            if (!f.exists()) return "File not found: workspace/" + relPath;
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[(int) Math.min(f.length(), 12000)];
                int n = in.read(buf);
                return n > 0 ? new String(buf, 0, n, UTF_8) : "(empty file)";
            }
        } catch (Exception ex) {
            return "file_read failed: " + ex.getMessage();
        }
    }

    private static String workspaceList(Context ctx) {
        File root = workspaceDir(ctx);
        StringBuilder sb = new StringBuilder("Orbit Workspace files:\n");
        List<String> files = new ArrayList<>();
        collectFiles(root, "", files);
        if (files.isEmpty()) return "Workspace is empty.";
        for (String s : files) sb.append("- ").append(s).append("\n");
        return sb.toString().trim();
    }

    private static void collectFiles(File dir, String prefix, List<String> out) {
        File[] list = dir.listFiles();
        if (list == null) return;
        Arrays.sort(list, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : list) {
            if (out.size() >= 40) return;
            String p = prefix.isEmpty() ? f.getName() : (prefix + "/" + f.getName());
            if (f.isDirectory()) collectFiles(f, p, out);
            else out.add(p + " (" + f.length() + " B)");
        }
    }

    private static String readClipboard(Context ctx) {
        final String[] holder = new String[]{""};
        final Object lock = new Object();
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(ctx);
                    if (cs != null) holder[0] = cs.toString();
                }
            } catch (Exception ignored) {}
            synchronized (lock) { lock.notifyAll(); }
        });
        synchronized (lock) { try { lock.wait(1000); } catch (InterruptedException ignored) {} }
        return holder[0].isEmpty() ? "Clipboard is empty" : ("Clipboard: " + holder[0]);
    }

    private static String writeClipboard(Context ctx, String text) {
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Orbit", text != null ? text : ""));
            } catch (Exception ignored) {}
        });
        return "Copied to clipboard";
    }

    private static String deviceStateSummary(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Time: ").append(new SimpleDateFormat("EEE, MMM d yyyy HH:mm:ss z", Locale.US).format(new Date())).append("\n");
        try {
            BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                boolean chg = bm.isCharging();
                sb.append("Battery: ").append(pct).append("%").append(chg ? " (charging)" : "").append("\n");
            }
        } catch (Exception ignored) {}
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                sb.append("Media volume: ").append(Math.round(cur * 100f / max)).append("%");
                sb.append(am.isMusicActive() ? " (playing)" : " (idle)").append("\n");
            }
        } catch (Exception ignored) {}
        String bt = BluetoothAudioHelper.connectedHeadsetName(ctx);
        sb.append("Bluetooth audio: ").append(bt.isEmpty() ? "none" : bt).append("\n");
        sb.append("Native Automation: ").append(OrbitAutomationService.isRunning() ? "active" : "paused").append("\n");
        sb.append("Wake Word: ").append(OrbitWakeWordService.isRunning() ? "active" : "off");
        return sb.toString();
    }

    private static String evalMath(String expr) {
        if (expr == null || expr.trim().isEmpty()) return "Missing expression";
        try {
            double val = new MathParser(expr).parse();
            if (val == Math.rint(val) && Math.abs(val) < 1e15) return expr.trim() + " = " + (long) val;
            return expr.trim() + " = " + String.format(Locale.US, "%.6f", val).replaceAll("0+$", "").replaceAll("\\.$", "");
        } catch (Exception ex) {
            return "Math error: " + ex.getMessage();
        }
    }

    private static class MathParser {
        final String s; int pos = -1, ch;
        MathParser(String str) { this.s = str; }
        void next() { ch = (++pos < s.length()) ? s.charAt(pos) : -1; }
        boolean eat(int c) { while (ch == ' ') next(); if (ch == c) { next(); return true; } return false; }
        double parse() { next(); double x = parseExpr(); if (pos < s.length()) throw new RuntimeException("Unexpected: " + (char) ch); return x; }
        double parseExpr() { double x = parseTerm(); for (;;) { if (eat('+')) x += parseTerm(); else if (eat('-')) x -= parseTerm(); else return x; } }
        double parseTerm() { double x = parseFactor(); for (;;) { if (eat('*')) x *= parseFactor(); else if (eat('/')) x /= parseFactor(); else if (eat('%')) x %= parseFactor(); else return x; } }
        double parseFactor() {
            if (eat('+')) return parseFactor();
            if (eat('-')) return -parseFactor();
            double x;
            int sp = pos;
            if (eat('(')) { x = parseExpr(); eat(')'); }
            else if ((ch >= '0' && ch <= '9') || ch == '.') {
                while ((ch >= '0' && ch <= '9') || ch == '.') next();
                x = Double.parseDouble(s.substring(sp, pos));
            } else if (ch >= 'a' && ch <= 'z') {
                while (ch >= 'a' && ch <= 'z') next();
                String fn = s.substring(sp, pos);
                if (fn.equals("pi")) return Math.PI;
                if (fn.equals("e")) return Math.E;
                x = parseFactor();
                switch (fn) {
                    case "sqrt": x = Math.sqrt(x); break;
                    case "abs": x = Math.abs(x); break;
                    case "sin": x = Math.sin(Math.toRadians(x)); break;
                    case "cos": x = Math.cos(Math.toRadians(x)); break;
                    case "tan": x = Math.tan(Math.toRadians(x)); break;
                    case "log": x = Math.log10(x); break;
                    case "ln": x = Math.log(x); break;
                    default: throw new RuntimeException("Unknown fn: " + fn);
                }
            } else throw new RuntimeException("Unexpected: " + (char) ch);
            if (eat('^')) x = Math.pow(x, parseFactor());
            return x;
        }
    }

    public static String openApp(Context ctx, String q) {
        if (q == null || q.isEmpty()) return "Missing app name";
        PackageManager pm = ctx.getPackageManager();
        Intent direct = pm.getLaunchIntentForPackage(q);
        if (direct != null) {
            direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(direct);
            return "Opened " + q;
        }
        String low = q.toLowerCase(Locale.US);
        for (Map.Entry<String, String> e : installedApps(ctx).entrySet()) {
            if (e.getKey().toLowerCase(Locale.US).contains(low) || e.getValue().toLowerCase(Locale.US).contains(low)) {
                Intent li = pm.getLaunchIntentForPackage(e.getValue());
                if (li != null) {
                    li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(li);
                    return "Opened " + e.getKey();
                }
            }
        }
        return "App not found: " + q;
    }

    private static String dispatchMediaKey(Context ctx, int keyCode, String okMsg) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return "Audio service unavailable";
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
        return okMsg;
    }

    private static String xmlEsc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** Compiles a structured Ability into a real Tasker .tsk.xml with AutoInput v2 actions. */
    public static String writeTaskerXml(Context ctx, Ability a) throws IOException {
        long now = System.currentTimeMillis();
        int taskId = (int) (Math.abs(a.taskName.hashCode()) % 800) + 100;
        StringBuilder xml = new StringBuilder();
        xml.append("<TaskerData sr=\"\" dvi=\"1\" tv=\"6.3.13\">\n");
        xml.append("\t<Task sr=\"task").append(taskId).append("\">\n");
        xml.append("\t\t<cdate>").append(now).append("</cdate>\n");
        xml.append("\t\t<edate>").append(now).append("</edate>\n");
        xml.append("\t\t<id>").append(taskId).append("</id>\n");
        xml.append("\t\t<nme>").append(xmlEsc(a.taskName)).append("</nme>\n");

        for (int i = 0; i < a.steps.length(); i++) {
            JSONObject st = a.steps.optJSONObject(i);
            if (st == null) continue;
            String type = st.optString("type", "").toLowerCase(Locale.US);
            xml.append("\t\t<Action sr=\"act").append(i).append("\" ve=\"7\">\n");
            switch (type) {
                case "launch_app": {
                    String pkg = st.optString("pkg", "");
                    xml.append("\t\t\t<code>20</code>\n");
                    xml.append("\t\t\t<App sr=\"arg0\">\n");
                    xml.append("\t\t\t\t<appClass></appClass>\n");
                    xml.append("\t\t\t\t<appPkg>").append(xmlEsc(pkg)).append("</appPkg>\n");
                    xml.append("\t\t\t\t<label>").append(xmlEsc(pkg)).append("</label>\n");
                    xml.append("\t\t\t</App>\n");
                    xml.append("\t\t\t<Str sr=\"arg1\" ve=\"3\"/>\n");
                    xml.append("\t\t\t<Int sr=\"arg2\" val=\"0\"/>\n");
                    xml.append("\t\t\t<Int sr=\"arg3\" val=\"0\"/>\n");
                    break;
                }
                case "wait": {
                    int ms = st.optInt("ms", 1000);
                    xml.append("\t\t\t<code>30</code>\n");
                    xml.append("\t\t\t<Int sr=\"arg0\" val=\"").append(ms % 1000).append("\"/>\n");
                    xml.append("\t\t\t<Int sr=\"arg1\" val=\"").append(ms / 1000).append("\"/>\n");
                    xml.append("\t\t\t<Int sr=\"arg2\" val=\"0\"/>\n");
                    xml.append("\t\t\t<Int sr=\"arg3\" val=\"0\"/>\n");
                    xml.append("\t\t\t<Int sr=\"arg4\" val=\"0\"/>\n");
                    break;
                }
                case "url":
                case "browse_url": {
                    xml.append("\t\t\t<code>104</code>\n");
                    xml.append("\t\t\t<Str sr=\"arg0\" ve=\"3\">").append(xmlEsc(st.optString("uri", st.optString("url", "")))).append("</Str>\n");
                    break;
                }
                case "flash": {
                    xml.append("\t\t\t<code>548</code>\n");
                    xml.append("\t\t\t<Str sr=\"arg0\" ve=\"3\">").append(xmlEsc(st.optString("text", "Done"))).append("</Str>\n");
                    xml.append("\t\t\t<Int sr=\"arg1\" val=\"0\"/>\n");
                    break;
                }
                case "say": {
                    xml.append("\t\t\t<code>559</code>\n");
                    xml.append("\t\t\t<Str sr=\"arg0\" ve=\"3\">").append(xmlEsc(st.optString("text", ""))).append("</Str>\n");
                    xml.append("\t\t\t<Str sr=\"arg1\" ve=\"3\">default:default</Str>\n");
                    xml.append("\t\t\t<Int sr=\"arg2\" val=\"3\"/>\n");
                    xml.append("\t\t\t<Int sr=\"arg3\" val=\"5\"/>\n");
                    xml.append("\t\t\t<Int sr=\"arg4\" val=\"5\"/>\n");
                    xml.append("\t\t\t<Int sr=\"arg5\" val=\"1\"/>\n");
                    xml.append("\t\t\t<Int sr=\"arg6\" val=\"0\"/>\n");
                    xml.append("\t\t\t<Int sr=\"arg7\" val=\"0\"/>\n");
                    break;
                }
                case "autoinput_click":
                case "autoinput_write":
                case "autoinput_global": {
                    String text = st.optString("text", "");
                    String fieldId = st.optString("id", "");
                    String gAct = st.optString("action", "Back");
                    String aiAction = type.equals("autoinput_click") ? "16" : (type.equals("autoinput_write") ? "2097152" : "16");
                    String fieldType = !fieldId.isEmpty() ? "Id" : "Text";
                    String fieldVal = !fieldId.isEmpty() ? fieldId : text;
                    String params = type.equals("autoinput_global")
                        ? "{\"action\":\"" + gAct + "\"}"
                        : "{\"action\":\"" + (type.equals("autoinput_write") ? "Write" : "Click") + "\",\"type\":\"" + fieldType + "\",\"value\":\"" + fieldVal.replace("\"", "\\\"") + "\"}";
                    xml.append("\t\t\t<code>1732635924</code>\n");
                    xml.append("\t\t\t<Bundle sr=\"arg0\">\n");
                    xml.append("\t\t\t\t<Vals sr=\"val\">\n");
                    xml.append("\t\t\t\t\t<ActionId>").append(xmlEsc(fieldVal)).append("</ActionId>\n");
                    xml.append("\t\t\t\t\t<ActionType>").append(aiAction).append("</ActionType>\n");
                    xml.append("\t\t\t\t\t<FieldSelectionType>").append(fieldType).append("</FieldSelectionType>\n");
                    xml.append("\t\t\t\t\t<com.twofortyfouram.locale.intent.extra.BLURB>AutoInput: ").append(xmlEsc(type + " " + fieldVal)).append("</com.twofortyfouram.locale.intent.extra.BLURB>\n");
                    xml.append("\t\t\t\t\t<net.dinglisch.android.tasker.extras.VARIABLE_REPLACE_KEYS>ActionId ActionType FieldSelectionType</net.dinglisch.android.tasker.extras.VARIABLE_REPLACE_KEYS>\n");
                    xml.append("\t\t\t\t\t<parameters>").append(xmlEsc(params)).append("</parameters>\n");
                    xml.append("\t\t\t\t</Vals>\n");
                    xml.append("\t\t\t</Bundle>\n");
                    xml.append("\t\t\t<Str sr=\"arg1\" ve=\"3\">com.joaomgcd.autoinput</Str>\n");
                    xml.append("\t\t\t<Str sr=\"arg2\" ve=\"3\">com.joaomgcd.autoinput.activity.ActivityConfigPerformAction</Str>\n");
                    xml.append("\t\t\t<Int sr=\"arg3\" val=\"20\"/>\n");
                    break;
                }
                default: {
                    xml.append("\t\t\t<code>548</code>\n");
                    xml.append("\t\t\t<Str sr=\"arg0\" ve=\"3\">Orbit step: ").append(xmlEsc(type)).append("</Str>\n");
                    xml.append("\t\t\t<Int sr=\"arg1\" val=\"0\"/>\n");
                    break;
                }
            }
            xml.append("\t\t</Action>\n");
        }
        xml.append("\t</Task>\n");
        xml.append("</TaskerData>\n");

        File dir = new File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "OrbitAbilities");
        dir.mkdirs();
        String safe = a.taskName.replaceAll("[^a-zA-Z0-9._-]", "_");
        File out = new File(dir, safe + ".tsk.xml");
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(xml.toString().getBytes(UTF_8));
        }
        return out.getAbsolutePath();
    }

    public static String importToTasker(Context ctx, Ability a) {
        try {
            if (a.xmlPath.isEmpty() || !new File(a.xmlPath).exists()) {
                a.xmlPath = writeTaskerXml(ctx, a);
                upsert(ctx, a);
            }
            StrictMode.VmPolicy old = StrictMode.getVmPolicy();
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().build());
            try {
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(Uri.fromFile(new File(a.xmlPath)), "text/xml");
                i.setPackage("net.dinglisch.android.taskerm");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                ctx.startActivity(i);
            } finally {
                StrictMode.setVmPolicy(old);
            }
            return "Opened in Tasker (" + new File(a.xmlPath).getName() + ")";
        } catch (Exception ex) {
            return "Tasker import error: " + ex.getMessage();
        }
    }

    public static String execute(Context ctx, Ability a, String par1, String par2) {
        try {
            if ("intent".equals(a.kind)) {
                Intent i;
                if (!a.action.isEmpty()) {
                    i = new Intent(a.action);
                    if (!a.uri.isEmpty()) i.setData(Uri.parse(a.uri));
                    if (!a.pkg.isEmpty()) i.setPackage(a.pkg);
                } else if (!a.pkg.isEmpty()) {
                    i = ctx.getPackageManager().getLaunchIntentForPackage(a.pkg);
                    if (i == null) return "App not installed: " + a.pkg;
                } else {
                    return "Ability has no action or package";
                }
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return "Ran " + a.name;
            }
            if (a.steps != null && a.steps.length() > 0) {
                if (!OrbitAutomationService.isRunning()) {
                    return "Enable Orbit Native Automation in Accessibility Settings";
                }
                OrbitAutomationService.runMacroAsync(ctx, a.steps, par1, par2, null);
                return "Running native macro: " + a.name + " (" + a.steps.length() + " steps)";
            }
            return "Ability has no steps or intent";
        } catch (Exception ex) {
            return "Ability failed: " + ex.getMessage();
        }
    }
}
