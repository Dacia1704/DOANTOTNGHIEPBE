package com.tamdaptit.rentalmanagement.chat.service;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.tamdaptit.rentalmanagement.chat.dto.response.LinkPreviewResponse;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

@Service
public class LinkPreviewService {
    private static final int MAX_BYTES = 256 * 1024;
    private static final int MAX_CACHE_SIZE = 200;

    private static final Pattern META_TAG_PATTERN = Pattern.compile(
        "<meta\\s+([^>]+?)>",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );
    private static final Pattern ATTR_PATTERN = Pattern.compile(
        "([a-zA-Z0-9:_-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern TITLE_PATTERN = Pattern.compile(
        "<title[^>]*>(.*?)</title>",
        Pattern.CASE_INSENSITIVE | Pattern.DOTALL
    );

    private final HttpClient httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(4))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    private final Map<String, LinkPreviewResponse> cache = Collections.synchronizedMap(
        new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, LinkPreviewResponse> eldest) {
                return size() > MAX_CACHE_SIZE;
            }
        }
    );

    public LinkPreviewResponse fetch(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }

        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }

        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null ||
            (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            return null;
        }

        String normalized = uri.toString();
        LinkPreviewResponse cached = cache.get(normalized);
        if (cached != null) {
            return cached;
        }

        if (!isSafePublicHost(host)) {
            return null;
        }

        try {
            HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(4))
                .header("User-Agent", "Mozilla/5.0 (compatible; TroTotLinkPreview/1.0)")
                .header("Accept", "text/html,application/xhtml+xml")
                .GET()
                .build();

            HttpResponse<InputStream> response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofInputStream()
            );

            if (response.statusCode() < 200 || response.statusCode() >= 400) {
                return null;
            }

            String contentType = response.headers().firstValue("Content-Type").orElse("");
            if (!contentType.isEmpty() && !contentType.toLowerCase().contains("text/html")) {
                return null;
            }

            String html = readLimited(response.body());
            LinkPreviewResponse parsed = parseMetadata(uri, html);
            if (parsed != null) {
                cache.put(normalized, parsed);
            }
            return parsed;
        } catch (Exception ex) {
            return null;
        }
    }

    private boolean isSafePublicHost(String host) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                return false;
            }
            for (InetAddress address : addresses) {
                if (address.isAnyLocalAddress()
                    || address.isLoopbackAddress()
                    || address.isLinkLocalAddress()
                    || address.isSiteLocalAddress()
                    || address.isMulticastAddress()) {
                    return false;
                }
            }
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private String readLimited(InputStream stream) throws IOException {
        try (stream) {
            byte[] buffer = new byte[8192];
            int total = 0;
            StringBuilder sb = new StringBuilder();
            int read;
            while (total < MAX_BYTES && (read = stream.read(buffer, 0, Math.min(buffer.length, MAX_BYTES - total))) != -1) {
                sb.append(new String(buffer, 0, read, StandardCharsets.UTF_8));
                total += read;
            }
            return sb.toString();
        }
    }

    private LinkPreviewResponse parseMetadata(URI baseUri, String html) {
        String ogTitle = null;
        String ogDescription = null;
        String metaDescription = null;
        String ogImage = null;

        Matcher metaMatcher = META_TAG_PATTERN.matcher(html);
        while (metaMatcher.find()) {
            String attrs = metaMatcher.group(1);
            String key = null;
            String content = null;

            Matcher attrMatcher = ATTR_PATTERN.matcher(attrs);
            while (attrMatcher.find()) {
                String name = attrMatcher.group(1).toLowerCase();
                String value = attrMatcher.group(2) != null ? attrMatcher.group(2)
                    : attrMatcher.group(3) != null ? attrMatcher.group(3)
                    : attrMatcher.group(4);
                if (value == null) continue;
                if (name.equals("property") || name.equals("name")) {
                    key = value.trim().toLowerCase();
                } else if (name.equals("content")) {
                    content = HtmlUtils.htmlUnescape(value.trim());
                }
            }

            if (key == null || content == null || content.isEmpty()) continue;
            switch (key) {
                case "og:title", "twitter:title" -> {
                    if (ogTitle == null) ogTitle = content;
                }
                case "og:description", "twitter:description" -> {
                    if (ogDescription == null) ogDescription = content;
                }
                case "description" -> {
                    if (metaDescription == null) metaDescription = content;
                }
                case "og:image", "twitter:image" -> {
                    if (ogImage == null) ogImage = resolveUrl(baseUri, content);
                }
                default -> {}
            }
        }

        if (ogTitle == null) {
            Matcher titleMatcher = TITLE_PATTERN.matcher(html);
            if (titleMatcher.find()) {
                ogTitle = HtmlUtils.htmlUnescape(titleMatcher.group(1).replaceAll("\\s+", " ").trim());
            }
        }

        String description = ogDescription != null ? ogDescription : metaDescription;
        if ((ogTitle == null || ogTitle.isBlank()) && (description == null || description.isBlank())) {
            return null;
        }

        return LinkPreviewResponse.builder()
            .url(baseUri.toString())
            .title(ogTitle != null && !ogTitle.isBlank() ? ogTitle : baseUri.getHost())
            .description(description)
            .image(ogImage)
            .host(baseUri.getHost())
            .build();
    }

    private String resolveUrl(URI baseUri, String candidate) {
        try {
            URI resolved = baseUri.resolve(candidate);
            String scheme = resolved.getScheme();
            if (scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                return resolved.toString();
            }
            return null;
        } catch (Exception ex) {
            return null;
        }
    }
}
