package com.campusshowcase.host;

import android.net.Uri;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.util.HashSet;
import org.json.JSONArray;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

final class AgentSearch {
    private static final String SOGOU = "https://m.sogou.com/web/searchList.jsp";
    private static final String DUCKDUCKGO = "https://html.duckduckgo.com/html/";
    private static final int MAX_PAGE = 1024 * 1024;

    static JSONArray search(String query, AgentHttp.Control control) throws Exception {
        boolean chinese = query.matches("(?s).*\\p{IsHan}.*");
        boolean empty = false;
        for (String engine : chinese ? new String[]{SOGOU, DUCKDUCKGO} : new String[]{DUCKDUCKGO, SOGOU}) {
            control.check();
            try {
                JSONArray items = fetch(query, engine, control);
                if (items.length() > 0) return items;
                empty = true;
            } catch (IOException unavailable) {
                control.check();
            }
        }
        if (empty) return new JSONArray();
        throw new IOException("网页搜索暂时不可用，搜索引擎可能限流或要求验证，请稍后重试");
    }

    private static JSONArray fetch(String query, String engine, AgentHttp.Control control) throws Exception {
        var address = Uri.parse(engine).buildUpon()
                .appendQueryParameter(engine.equals(SOGOU) ? "keyword" : "q", query).build();
        var connection = AgentHttp.open(URI.create(address.toString()), control);
        try {
            connection.setConnectTimeout(7000);
            connection.setReadTimeout(10000);
            connection.setRequestProperty("Accept", "text/html");
            connection.setRequestProperty("User-Agent", "DimenLink/1.0");
            if (connection.getResponseCode() != 200) throw new IOException("搜索页面不可用");
            try (var input = connection.getInputStream()) {
                byte[] html = CharacterCardFile.read(input, MAX_PAGE);
                try (var page = new ByteArrayInputStream(html)) {
                    return parse(Jsoup.parse(page, null, engine), engine.equals(SOGOU));
                }
            }
        } finally {
            control.clear(connection);
            connection.disconnect();
        }
    }

    static JSONArray parse(Document page, boolean sogou) throws Exception {
        var results = new JSONArray();
        var seen = new HashSet<String>();
        var links = page.select(sogou ? "[class*=card_normal_result__cardFrame] a.click-sugg-title" : ".result__a");
        for (var link : links) {
            String title = link.text().trim();
            String url = resultUrl(link.attr("href"), sogou);
            if (title.isEmpty() || url.isEmpty() || !seen.add(url)) continue;
            var card = link.closest(sogou ? "[class*=card_normal_result__cardFrame]" : ".result");
            var snippet = card == null ? null : card.selectFirst(sogou ? ".click-sugg-content" : ".result__snippet");
            results.put(PhoneClient.object("title", PhoneAgent.bound(title, 260), "url", url,
                    "description", snippet == null ? "" : PhoneAgent.bound(snippet.text(), 650)));
            if (results.length() == 6) break;
        }
        if (results.length() == 0) {
            String text = page.body().text();
            boolean noResults = sogou ? text.contains("没有找到相关")
                    : page.selectFirst(".no-results") != null || text.contains("No results found for");
            if (!noResults) throw new IOException("搜索页面未提供可读取的结果");
        }
        return results;
    }

    private static String resultUrl(String href, boolean sogou) throws java.io.UnsupportedEncodingException {
        try {
            URI base = URI.create(sogou ? SOGOU : DUCKDUCKGO);
            URI link = base.resolve(href);
            if (sogou && "m.sogou.com".equalsIgnoreCase(link.getHost()))
                return validLink(queryValue(link, "pcurl", "url"));
            if (!sogou && ("duckduckgo.com".equalsIgnoreCase(link.getHost())
                    || "html.duckduckgo.com".equalsIgnoreCase(link.getHost())) && "/l/".equals(link.getPath()))
                return validLink(queryValue(link, "uddg"));
            return href.startsWith("http://") || href.startsWith("https://") ? validLink(href) : "";
        } catch (IllegalArgumentException malformed) {
            return "";
        }
    }

    private static String queryValue(URI link, String... keys) throws java.io.UnsupportedEncodingException {
        String query = link.getRawQuery();
        if (query == null) return "";
        for (String key : keys) {
            for (String pair : query.split("&")) {
                if (pair.startsWith(key + "="))
                    return URLDecoder.decode(pair.substring(key.length() + 1), java.nio.charset.StandardCharsets.UTF_8.name());
            }
        }
        return "";
    }

    private static String validLink(String value) {
        URI uri = URI.create(value);
        return uri.getHost() != null && uri.getUserInfo() == null
                && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) ? value : "";
    }
}
