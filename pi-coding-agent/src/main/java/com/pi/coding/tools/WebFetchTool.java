package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.stream.CancellationToken;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in "web_fetch" tool using JDK 17 HttpClient (zero heavy dependencies):
 * - Enforces SSRF protection (blocks loopback, private, link-local/IMDS, CGNAT, ULA, localhost on every redirect hop)
 * - Cleans HTML into readable plain text / lightweight Markdown
 * - Truncates oversized pages via Truncate.truncateHead
 */
public final class WebFetchTool implements AgentTool {

    private static final int MAX_REDIRECTS = 5;
    private static final int DEFAULT_MAX_CHARS = 20_000;
    private static final int HARD_MAX_CHARS = 50_000;

    private static final Pattern TITLE_RE = Pattern.compile("<title[^>]*>([\\s\\S]*?)</title>", Pattern.CASE_INSENSITIVE);
    private static final Pattern STRIP_BLOCKS_RE = Pattern.compile(
            "<(script|style|noscript|svg|iframe)[^>]*>[\\s\\S]*?</\\1>|<!--[\\s\\S]*?-->",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern HEADING_RE = Pattern.compile("<h([1-3])[^>]*>([\\s\\S]*?)</h\\1>", Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK_RE = Pattern.compile("<a[^>]+href=[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)</a>", Pattern.CASE_INSENSITIVE);
    private static final Pattern LIST_ITEM_RE = Pattern.compile("<li[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern BLOCK_BREAK_RE = Pattern.compile("</?(?:p|div|section|article|br|tr|ul|ol|pre|blockquote|hr)[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANY_TAG_RE = Pattern.compile("<[^>]+>");

    private final HttpClient httpClient;
    private final boolean enforceSsrf;

    public WebFetchTool() {
        this(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(), true);
    }

    WebFetchTool(HttpClient httpClient, boolean enforceSsrf) {
        this.httpClient = httpClient;
        this.enforceSsrf = enforceSsrf;
    }

    @Override
    public String name() {
        return "web_fetch";
    }

    @Override
    public String description() {
        return "Fetch a public HTTP/HTTPS web page and extract clean readable text/Markdown. "
                + "Blocks private/loopback/internal IP addresses (SSRF protection) and truncates long responses.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("url", Map.of("type", "string", "description", "Public http:// or https:// URL to fetch"));
        props.put("maxChars", Map.of("type", "integer", "description", "Optional max characters to return (default: 20000, max: 50000)"));
        return Map.of("type", "object", "properties", props, "required", List.of("url"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) throws Exception {
        String rawUrl = args.get("url") == null ? null : String.valueOf(args.get("url")).trim();
        if (rawUrl == null || rawUrl.isBlank()) {
            return AgentToolResult.error("Missing required parameter: url");
        }
        int maxChars = args.get("maxChars") instanceof Number n
                ? Math.max(500, Math.min(HARD_MAX_CHARS, n.intValue()))
                : DEFAULT_MAX_CHARS;

        URI currentUri;
        try {
            currentUri = URI.create(rawUrl);
        } catch (Exception e) {
            return AgentToolResult.error("Invalid URL: " + e.getMessage());
        }

        HttpResponse<byte[]> response = null;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (signal != null && signal.isCancelled()) {
                return AgentToolResult.error("Request cancelled");
            }
            if (enforceSsrf) {
                String ssrfErr = validatePublicUri(currentUri);
                if (ssrfErr != null) {
                    return AgentToolResult.error("SSRF blocked: " + ssrfErr);
                }
            } else {
                String scheme = currentUri.getScheme() == null ? "" : currentUri.getScheme().toLowerCase(Locale.ROOT);
                if (!"http".equals(scheme) && !"https".equals(scheme)) {
                    return AgentToolResult.error("Only http:// and https:// URLs are supported");
                }
            }

            HttpRequest req = HttpRequest.newBuilder(currentUri)
                    .timeout(Duration.ofSeconds(20))
                    .header("User-Agent", "pi-java-agent/1.1 (+https://github.com/KeepRising-l/PiAgent-java)")
                    .header("Accept", "text/html, text/markdown, text/plain, application/json;q=0.9, */*;q=0.5")
                    .GET()
                    .build();

            response = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            int status = response.statusCode();
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                String loc = response.headers().firstValue("Location").orElse(null);
                if (loc == null || loc.isBlank()) {
                    break;
                }
                currentUri = currentUri.resolve(loc.trim());
                continue;
            }
            break;
        }

        if (response == null) {
            return AgentToolResult.error("Failed to fetch URL: " + rawUrl);
        }
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            return AgentToolResult.error("HTTP " + status + " while fetching " + currentUri);
        }

        String contentType = response.headers().firstValue("Content-Type").orElse("text/plain");
        String rawBody = new String(response.body(), StandardCharsets.UTF_8);

        String title = null;
        String cleaned;
        if (contentType.toLowerCase(Locale.ROOT).contains("html") || startsWithHtml(rawBody)) {
            title = extractTitle(rawBody);
            cleaned = htmlToReadableText(rawBody);
        } else {
            cleaned = rawBody.replace("\r\n", "\n").trim();
        }

        if (cleaned.length() > maxChars) {
            cleaned = cleaned.substring(0, maxChars) + "\n\n[Truncated at " + maxChars + " chars]";
        }
        Truncate.TruncationResult trunc = Truncate.truncateHead(
                cleaned, Truncate.DEFAULT_MAX_LINES, Truncate.DEFAULT_MAX_BYTES
        );

        StringBuilder out = new StringBuilder();
        out.append("URL: ").append(currentUri).append('\n');
        if (title != null && !title.isBlank()) {
            out.append("Title: ").append(title).append('\n');
        }
        out.append('\n').append(trunc.content());
        if (trunc.truncated()) {
            out.append("\n\n[Truncated by ").append(trunc.truncatedBy()).append("]");
        }

        return AgentToolResult.text(out.toString(), Map.of(
                "url", currentUri.toString(),
                "status", status,
                "contentType", contentType,
                "truncated", trunc.truncated()
        ));
    }

    /**
     * Validates that the URI uses http/https and resolves exclusively to public, non-internal IP addresses.
     * Returns null when safe, or a descriptive error reason when blocked.
     */
    public static String validatePublicUri(URI uri) {
        if (uri == null) {
            return "URL is null";
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return "Only http and https schemes are allowed (got: " + scheme + ")";
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return "Missing host";
        }
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lowerHost)
                || lowerHost.endsWith(".localhost")
                || lowerHost.endsWith(".local")
                || lowerHost.endsWith(".internal")) {
            return "Access to local/internal hostname is forbidden: " + host;
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                return "Could not resolve host: " + host;
            }
            for (InetAddress addr : addresses) {
                if (isPrivateOrReserved(addr)) {
                    return "Host " + host + " resolved to non-public IP address (" + addr.getHostAddress() + ")";
                }
            }
            return null;
        } catch (Exception e) {
            return "Failed to resolve host " + host + ": " + e.getMessage();
        }
    }

    static boolean isPrivateOrReserved(InetAddress addr) {
        if (addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress()) {
            return true;
        }
        byte[] b = addr.getAddress();
        if (b.length == 4) {
            int o0 = b[0] & 0xFF;
            int o1 = b[1] & 0xFF;
            // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 169.254.0.0/16 (IMDS), 192.0.0.0/24
            if (o0 == 0) return true;
            if (o0 == 100 && o1 >= 64 && o1 <= 127) return true;
            if (o0 == 169 && o1 == 254) return true;
        } else if (b.length == 16) {
            int first = b[0] & 0xFF;
            // IPv6 Unique Local fc00::/7
            if ((first & 0xFE) == 0xFC) return true;
        }
        return false;
    }

    static String extractTitle(String html) {
        Matcher m = TITLE_RE.matcher(html);
        if (m.find()) {
            return decodeEntities(ANY_TAG_RE.matcher(m.group(1)).replaceAll("")).replaceAll("\\s+", " ").trim();
        }
        return null;
    }

    static String htmlToReadableText(String html) {
        String s = STRIP_BLOCKS_RE.matcher(html).replaceAll(" ");
        // Convert headings h1-h3 to Markdown
        Matcher hm = HEADING_RE.matcher(s);
        StringBuffer hb = new StringBuffer();
        while (hm.find()) {
            int level = Integer.parseInt(hm.group(1));
            String inner = ANY_TAG_RE.matcher(hm.group(2)).replaceAll("").replaceAll("\\s+", " ").trim();
            hm.appendReplacement(hb, Matcher.quoteReplacement("\n\n" + "#".repeat(level) + " " + inner + "\n\n"));
        }
        hm.appendTail(hb);
        s = hb.toString();

        // Convert links to [text](href) for http/https links
        Matcher lm = LINK_RE.matcher(s);
        StringBuffer lb = new StringBuffer();
        while (lm.find()) {
            String href = lm.group(1).trim();
            String text = ANY_TAG_RE.matcher(lm.group(2)).replaceAll("").replaceAll("\\s+", " ").trim();
            String rep = (text.isEmpty() || !href.startsWith("http")) ? text : "[" + text + "](" + href + ")";
            lm.appendReplacement(lb, Matcher.quoteReplacement(rep));
        }
        lm.appendTail(lb);
        s = lb.toString();

        s = LIST_ITEM_RE.matcher(s).replaceAll("\n- ");
        s = BLOCK_BREAK_RE.matcher(s).replaceAll("\n");
        s = ANY_TAG_RE.matcher(s).replaceAll("");
        s = decodeEntities(s);

        // Normalize whitespace & collapse excessive blank lines
        String[] lines = s.replace("\r\n", "\n").split("\n");
        StringBuilder clean = new StringBuilder();
        int blankRun = 0;
        for (String line : lines) {
            String trimmed = line.replaceAll("[ \\t]+", " ").trim();
            if (trimmed.isEmpty()) {
                blankRun++;
                if (blankRun <= 1 && !clean.isEmpty()) {
                    clean.append('\n');
                }
            } else {
                blankRun = 0;
                clean.append(trimmed).append('\n');
            }
        }
        return clean.toString().trim();
    }

    private static String decodeEntities(String s) {
        return s.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'");
    }

    private static boolean startsWithHtml(String s) {
        String trimmed = s.stripLeading().toLowerCase(Locale.ROOT);
        return trimmed.startsWith("<!doctype html") || trimmed.startsWith("<html");
    }
}
