package local.orbit;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Hermes / OpenClaw-class Web Search, Browser Reader & HTTP API Engine for Orbit v3.0.
 * Zero-key free defaults:
 *  - web_search: Firecrawl /v1/search (if key set) -> SearXNG (if URL set) -> DuckDuckGo HTML (free, zero-key)
 *  - web_fetch:  Firecrawl /v1/scrape (if key set) -> Crawl4AI (if URL set) -> Jina Reader r.jina.ai (free JS->Markdown) -> Direct HTTP
 *  - http_request: Full GET/POST/PUT/DELETE REST client
 */
public class WebTools {

    public static String search(Context ctx, String query, int limit) {
        if (query == null || query.trim().isEmpty()) return "Missing search query";
        limit = Math.max(1, Math.min(limit, 8));
        SharedPreferences prefs = ctx.getSharedPreferences("orbit", 0);
        String firecrawlKey = SecurePrefs.getSecret(prefs, "firecrawl_key").trim();
        String searxUrl = prefs.getString("searx_url", "").trim();

        // 1. Firecrawl Search (if API key configured)
        if (!firecrawlKey.isEmpty()) {
            try {
                String res = searchFirecrawl(firecrawlKey, query, limit);
                if (res != null && !res.isEmpty()) return res;
            } catch (Exception ignored) {}
        }

        // 2. Self-hosted SearXNG (if URL configured)
        if (!searxUrl.isEmpty()) {
            try {
                String res = searchSearx(searxUrl, query, limit);
                if (res != null && !res.isEmpty()) return res;
            } catch (Exception ignored) {}
        }

        // 3. Free zero-key DuckDuckGo HTML Search
        try {
            String res = searchDuckDuckGo(query, limit);
            if (res != null && !res.isEmpty()) return res;
        } catch (Exception ignored) {}

        // 4. Wikipedia OpenSearch fallback
        try {
            String res = searchWikipedia(query, limit);
            if (res != null && !res.isEmpty()) return res;
        } catch (Exception ignored) {}

        return "Web search returned no results for: " + query;
    }

    private static String searchFirecrawl(String apiKey, String query, int limit) throws Exception {
        JSONObject req = new JSONObject();
        req.put("query", query);
        req.put("limit", limit);
        Map<String, String> hdrs = new HashMap<>();
        hdrs.put("Authorization", "Bearer " + apiKey);
        hdrs.put("Content-Type", "application/json");
        String body = httpCall("POST", "https://api.firecrawl.dev/v1/search", hdrs, req.toString(), 20000);
        JSONObject root = new JSONObject(body);
        JSONArray data = root.optJSONArray("data");
        if (data == null || data.length() == 0) return null;
        StringBuilder sb = new StringBuilder("Web Search (Firecrawl) for \"" + query + "\":\n");
        for (int i = 0; i < Math.min(limit, data.length()); i++) {
            JSONObject item = data.getJSONObject(i);
            sb.append(i + 1).append(". ").append(item.optString("title", "Untitled"))
              .append("\n   URL: ").append(item.optString("url", ""))
              .append("\n   ").append(truncate(item.optString("description", item.optString("markdown", "")), 260)).append("\n");
        }
        return sb.toString().trim();
    }

    private static String searchSearx(String baseUrl, String query, int limit) throws Exception {
        String u = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String body = httpCall("GET", u + "/search?format=json&q=" + URLEncoder.encode(query, "UTF-8"), null, null, 15000);
        JSONObject root = new JSONObject(body);
        JSONArray results = root.optJSONArray("results");
        if (results == null || results.length() == 0) return null;
        StringBuilder sb = new StringBuilder("Web Search (SearXNG) for \"" + query + "\":\n");
        for (int i = 0; i < Math.min(limit, results.length()); i++) {
            JSONObject r = results.getJSONObject(i);
            sb.append(i + 1).append(". ").append(r.optString("title", "Untitled"))
              .append("\n   URL: ").append(r.optString("url", ""))
              .append("\n   ").append(truncate(r.optString("content", ""), 260)).append("\n");
        }
        return sb.toString().trim();
    }

    private static String searchDuckDuckGo(String query, int limit) throws Exception {
        Map<String, String> hdrs = new HashMap<>();
        hdrs.put("User-Agent", "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36");
        String html = httpCall("GET", "https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(query, "UTF-8"), hdrs, null, 15000);
        Pattern linkPat = Pattern.compile("class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL);
        Pattern snipPat = Pattern.compile("class=\"result__snippet\"[^>]*>(.*?)</(?:a|div)>", Pattern.DOTALL);
        Matcher lm = linkPat.matcher(html);
        Matcher sm = snipPat.matcher(html);
        StringBuilder sb = new StringBuilder("Web Search (DuckDuckGo) for \"" + query + "\":\n");
        int count = 0;
        while (lm.find() && count < limit) {
            String rawHref = unescapeHtml(lm.group(1));
            String url = extractDdgUrl(rawHref);
            String title = stripHtml(lm.group(2));
            String snippet = sm.find() ? stripHtml(sm.group(1)) : "";
            if (title.isEmpty() || url.isEmpty()) continue;
            count++;
            sb.append(count).append(". ").append(title)
              .append("\n   URL: ").append(url);
            if (!snippet.isEmpty()) sb.append("\n   ").append(truncate(snippet, 260));
            sb.append("\n");
        }
        return count > 0 ? sb.toString().trim() : null;
    }

    private static String searchWikipedia(String query, int limit) throws Exception {
        String url = "https://en.wikipedia.org/w/api.php?action=opensearch&limit=" + limit + "&format=json&search=" + URLEncoder.encode(query, "UTF-8");
        String body = httpCall("GET", url, null, null, 12000);
        JSONArray arr = new JSONArray(body);
        JSONArray titles = arr.optJSONArray(1);
        JSONArray descs = arr.optJSONArray(2);
        JSONArray links = arr.optJSONArray(3);
        if (titles == null || titles.length() == 0) return null;
        StringBuilder sb = new StringBuilder("Wikipedia results for \"" + query + "\":\n");
        for (int i = 0; i < titles.length(); i++) {
            sb.append(i + 1).append(". ").append(titles.optString(i))
              .append("\n   URL: ").append(links != null ? links.optString(i) : "")
              .append("\n   ").append(descs != null ? descs.optString(i) : "").append("\n");
        }
        return sb.toString().trim();
    }

    /** Fetches a web page as clean Markdown using Firecrawl, Crawl4AI, Jina Reader (free!), or direct HTTP. */
    public static String fetchUrl(Context ctx, String targetUrl, int maxChars) {
        if (targetUrl == null || targetUrl.trim().isEmpty()) return "Missing URL";
        targetUrl = targetUrl.trim();
        if (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://")) {
            targetUrl = "https://" + targetUrl;
        }
        if (!isSafePublicOrLanUrl(targetUrl)) return "Blocked unsafe URL scheme or metadata address";
        maxChars = Math.max(500, Math.min(maxChars, 12000));
        SharedPreferences prefs = ctx.getSharedPreferences("orbit", 0);
        String firecrawlKey = SecurePrefs.getSecret(prefs, "firecrawl_key").trim();
        String crawl4aiUrl = prefs.getString("crawl4ai_url", "").trim();
        String crawl4aiKey = SecurePrefs.getSecret(prefs, "crawl4ai_key").trim();

        // 1. Firecrawl /v1/scrape (if API key configured)
        if (!firecrawlKey.isEmpty()) {
            try {
                JSONObject req = new JSONObject();
                req.put("url", targetUrl);
                req.put("formats", new JSONArray().put("markdown"));
                Map<String, String> hdrs = new HashMap<>();
                hdrs.put("Authorization", "Bearer " + firecrawlKey);
                hdrs.put("Content-Type", "application/json");
                String body = httpCall("POST", "https://api.firecrawl.dev/v1/scrape", hdrs, req.toString(), 25000);
                JSONObject root = new JSONObject(body);
                JSONObject data = root.optJSONObject("data");
                if (data != null) {
                    String md = data.optString("markdown", "").trim();
                    if (!md.isEmpty()) return "[Firecrawl: " + targetUrl + "]\n" + truncate(md, maxChars);
                }
            } catch (Exception ignored) {}
        }

        // 2. Self-hosted Crawl4AI (if configured)
        if (!crawl4aiUrl.isEmpty()) {
            try {
                String u = crawl4aiUrl.endsWith("/") ? crawl4aiUrl.substring(0, crawl4aiUrl.length() - 1) : crawl4aiUrl;
                JSONObject req = new JSONObject();
                req.put("urls", new JSONArray().put(targetUrl));
                Map<String, String> hdrs = new HashMap<>();
                hdrs.put("Content-Type", "application/json");
                if (!crawl4aiKey.isEmpty()) hdrs.put("Authorization", "Bearer " + crawl4aiKey);
                String body = httpCall("POST", u + "/crawl", hdrs, req.toString(), 25000);
                if (body != null && !body.isEmpty()) {
                    return "[Crawl4AI: " + targetUrl + "]\n" + truncate(body, maxChars);
                }
            } catch (Exception ignored) {}
        }

        // 3. Free zero-key Jina Reader (renders JS pages into clean Markdown!)
        try {
            Map<String, String> hdrs = new HashMap<>();
            hdrs.put("Accept", "text/markdown");
            hdrs.put("X-No-Cache", "false");
            String md = httpCall("GET", "https://r.jina.ai/" + targetUrl, hdrs, null, 22000);
            if (md != null && md.trim().length() > 80) {
                return "[Web Page via Jina Reader: " + targetUrl + "]\n" + truncate(md.trim(), maxChars);
            }
        } catch (Exception ignored) {}

        // 4. Direct HTTP fetch + HTML text extraction
        try {
            Map<String, String> hdrs = new HashMap<>();
            hdrs.put("User-Agent", "Mozilla/5.0 (Linux; Android 15) OrbitAgent/3.0");
            String raw = httpCall("GET", targetUrl, hdrs, null, 15000);
            String clean = stripHtml(raw);
            return "[Direct Fetch: " + targetUrl + "]\n" + truncate(clean, maxChars);
        } catch (Exception ex) {
            return "Failed to fetch " + targetUrl + ": " + ex.getMessage();
        }
    }

    public static String httpRequest(String method, String urlStr, JSONObject headersObj, String bodyStr) {
        if (urlStr == null || urlStr.trim().isEmpty()) return "Missing URL";
        if (!isSafePublicOrLanUrl(urlStr.trim())) return "Blocked unsafe URL scheme or metadata address";
        method = (method == null || method.isEmpty()) ? "GET" : method.toUpperCase(Locale.US);
        Map<String, String> hdrs = new HashMap<>();
        if (headersObj != null) {
            Iterator<String> it = headersObj.keys();
            while (it.hasNext()) {
                String k = it.next();
                hdrs.put(k, headersObj.optString(k, ""));
            }
        }
        try {
            String resp = httpCall(method, urlStr.trim(), hdrs, bodyStr, 18000);
            return truncate(resp, 6000);
        } catch (Exception ex) {
            return "HTTP error: " + ex.getMessage();
        }
    }

    /** Blocks non-HTTP(S) schemes and cloud metadata SSRF targets (169.254.x.x / metadata.google.internal). */
    public static boolean isSafePublicOrLanUrl(String urlStr) {
        try {
            URL u = new URL(urlStr);
            String proto = u.getProtocol().toLowerCase(Locale.US);
            if (!"http".equals(proto) && !"https".equals(proto)) return false;
            String host = u.getHost().toLowerCase(Locale.US);
            if (host.isEmpty() || host.startsWith("169.254.") || host.equals("metadata.google.internal")
                || host.equals("0.0.0.0") || host.equals("[::]")) return false;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String httpCall(String method, String urlStr, Map<String, String> headers, String body, int timeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod(method);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(timeoutMs);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            if (body != null && !body.isEmpty() && ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method))) {
                conn.setDoOutput(true);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.getBytes(UTF_8));
                }
            }
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (is == null) return "HTTP " + code;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = br.read(buf)) != -1 && sb.length() < 64000) {
                    sb.append(buf, 0, n);
                }
            }
            if (code < 200 || code >= 400) throw new IOException("HTTP " + code + ": " + truncate(sb.toString(), 200));
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String extractDdgUrl(String href) {
        try {
            int idx = href.indexOf("uddg=");
            if (idx >= 0) {
                String sub = href.substring(idx + 5);
                int amp = sub.indexOf('&');
                if (amp > 0) sub = sub.substring(0, amp);
                return URLDecoder.decode(sub, "UTF-8");
            }
            if (href.startsWith("//")) return "https:" + href;
            return href;
        } catch (Exception e) {
            return href;
        }
    }

    private static String unescapeHtml(String s) {
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ");
    }

    private static String stripHtml(String html) {
        if (html == null) return "";
        String s = html.replaceAll("(?is)<script[^>]*>.*?</script>", " ")
                       .replaceAll("(?is)<style[^>]*>.*?</style>", " ")
                       .replaceAll("(?is)<[^>]+>", " ");
        s = unescapeHtml(s);
        return s.replaceAll("\\s+", " ").trim();
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : (s.substring(0, max) + "\n…[truncated]");
    }
}
