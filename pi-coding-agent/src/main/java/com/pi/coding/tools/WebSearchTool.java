package com.pi.coding.tools;

import com.pi.agent.model.AgentTool;
import com.pi.agent.model.AgentToolResult;
import com.pi.ai.stream.CancellationToken;
import com.pi.ai.util.PiJson;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Built-in "web_search" tool with pluggable search backends (Tavily, Serper, Brave, SearXNG).
 * Only mounted into AgentSession when a backend is configured via environment variables
 * (TAVILY_API_KEY / SERPER_API_KEY / BRAVE_API_KEY / SEARXNG_URL), avoiding wasted schema tokens otherwise.
 */
public final class WebSearchTool implements AgentTool {

    public enum Backend {
        TAVILY, SERPER, BRAVE, SEARXNG
    }

    public record SearchConfig(Backend backend, String apiKey, String endpointUrl) {
        public static SearchConfig fromEnvironment() {
            String tavily = env("TAVILY_API_KEY");
            if (tavily != null) {
                return new SearchConfig(Backend.TAVILY, tavily, "https://api.tavily.com/search");
            }
            String serper = env("SERPER_API_KEY");
            if (serper != null) {
                return new SearchConfig(Backend.SERPER, serper, "https://google.serper.dev/search");
            }
            String brave = env("BRAVE_API_KEY");
            if (brave != null) {
                return new SearchConfig(Backend.BRAVE, brave, "https://api.search.brave.com/res/v1/web/search");
            }
            String searxng = env("SEARXNG_URL");
            if (searxng != null) {
                return new SearchConfig(Backend.SEARXNG, null, searxng.replaceAll("/+$", "") + "/search");
            }
            return null;
        }

        private static String env(String name) {
            String v = System.getenv(name);
            return (v == null || v.isBlank()) ? null : v.trim();
        }
    }

    public record SearchHit(String title, String url, String snippet) {
    }

    private final SearchConfig config;
    private final HttpClient httpClient;

    public WebSearchTool(SearchConfig config) {
        this(config, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
    }

    public WebSearchTool(SearchConfig config, HttpClient httpClient) {
        this.config = config;
        this.httpClient = httpClient;
    }

    @Override
    public String name() {
        return "web_search";
    }

    @Override
    public String description() {
        return "Search the web and return concise results (title, url, snippet). "
                + "Pair with web_fetch(url) when you need the full content of a specific result.";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("query", Map.of("type", "string", "description", "Search query keywords"));
        props.put("maxResults", Map.of("type", "integer", "description", "Max results to return (default: 5, max: 10)"));
        return Map.of("type", "object", "properties", props, "required", List.of("query"));
    }

    @Override
    public AgentToolResult execute(
            String toolCallId,
            Map<String, Object> args,
            CancellationToken signal,
            Consumer<AgentToolResult> onUpdate
    ) throws Exception {
        String query = args.get("query") == null ? null : String.valueOf(args.get("query")).trim();
        if (query == null || query.isBlank()) {
            return AgentToolResult.error("Missing required parameter: query");
        }
        int maxResults = args.get("maxResults") instanceof Number n
                ? Math.max(1, Math.min(10, n.intValue()))
                : 5;

        List<SearchHit> hits = switch (config.backend()) {
            case TAVILY -> searchTavily(query, maxResults);
            case SERPER -> searchSerper(query, maxResults);
            case BRAVE -> searchBrave(query, maxResults);
            case SEARXNG -> searchSearxng(query, maxResults);
        };

        if (hits.isEmpty()) {
            return AgentToolResult.text("No search results found for: " + query, Map.of("count", 0, "backend", config.backend().name()));
        }

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hits.size(); i++) {
            SearchHit h = hits.get(i);
            sb.append(i + 1).append(". ").append(h.title()).append('\n');
            sb.append("   URL: ").append(h.url()).append('\n');
            if (h.snippet() != null && !h.snippet().isBlank()) {
                sb.append("   Snippet: ").append(h.snippet().replaceAll("\\s+", " ").trim()).append('\n');
            }
        }
        sb.append("\nUse web_fetch(url) to inspect a full page when needed.");
        return AgentToolResult.text(sb.toString().trim(), Map.of("count", hits.size(), "backend", config.backend().name()));
    }

    private List<SearchHit> searchTavily(String query, int maxResults) throws Exception {
        Map<String, Object> body = Map.of(
                "api_key", config.apiKey(),
                "query", query,
                "max_results", maxResults,
                "search_depth", "basic"
        );
        HttpRequest req = HttpRequest.newBuilder(URI.create(config.endpointUrl()))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(PiJson.stringify(body)))
                .build();
        Map<String, Object> json = sendJson(req);
        return extractList(json.get("results"), "title", "url", "content", maxResults);
    }

    private List<SearchHit> searchSerper(String query, int maxResults) throws Exception {
        Map<String, Object> body = Map.of("q", query, "num", maxResults);
        HttpRequest req = HttpRequest.newBuilder(URI.create(config.endpointUrl()))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("X-API-KEY", config.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(PiJson.stringify(body)))
                .build();
        Map<String, Object> json = sendJson(req);
        return extractList(json.get("organic"), "title", "link", "snippet", maxResults);
    }

    private List<SearchHit> searchBrave(String query, int maxResults) throws Exception {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        URI uri = URI.create(config.endpointUrl() + "?q=" + encoded + "&count=" + maxResults);
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .header("X-Subscription-Token", config.apiKey())
                .GET()
                .build();
        Map<String, Object> json = sendJson(req);
        Object webObj = json.get("web");
        Object results = webObj instanceof Map<?, ?> m ? m.get("results") : null;
        return extractList(results, "title", "url", "description", maxResults);
    }

    private List<SearchHit> searchSearxng(String query, int maxResults) throws Exception {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        URI uri = URI.create(config.endpointUrl() + "?q=" + encoded + "&format=json");
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .GET()
                .build();
        Map<String, Object> json = sendJson(req);
        return extractList(json.get("results"), "title", "url", "content", maxResults);
    }

    private Map<String, Object> sendJson(HttpRequest req) throws Exception {
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("Search backend HTTP " + resp.statusCode() + ": " + resp.body());
        }
        return PiJson.parseObject(resp.body());
    }

    private static List<SearchHit> extractList(
            Object rawList,
            String titleKey,
            String urlKey,
            String snippetKey,
            int limit
    ) {
        List<SearchHit> out = new ArrayList<>();
        if (!(rawList instanceof List<?> list)) {
            return out;
        }
        for (Object item : list) {
            if (out.size() >= limit) {
                break;
            }
            if (item instanceof Map<?, ?> m) {
                String title = str(m.get(titleKey));
                String url = str(m.get(urlKey));
                String snippet = str(m.get(snippetKey));
                if (!url.isBlank()) {
                    out.add(new SearchHit(title.isBlank() ? url : title, url, snippet));
                }
            }
        }
        return out;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
