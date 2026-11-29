package com.chicagoland.commuter.web;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Map;

/** Small wrapper around Java's HTTP client used by every outside data source. */
public final class Http {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20))
            .proxy(ProxySelector.getDefault())
            .build();

    private Http() {
    }

    public static String getString(String url, Duration timeout) throws IOException {
        return getString(url, timeout, Map.of());
    }

    public static String getString(String url, Duration timeout, Map<String, String> headers) throws IOException {
        HttpResponse<String> response = send(request(url, timeout, headers), HttpResponse.BodyHandlers.ofString());
        check(url, response.statusCode());
        return response.body();
    }

    public static byte[] getBytes(String url, Duration timeout, Map<String, String> headers) throws IOException {
        HttpResponse<byte[]> response = send(request(url, timeout, headers), HttpResponse.BodyHandlers.ofByteArray());
        check(url, response.statusCode());
        return response.body();
    }

    /** Downloads to {@code target}, replacing it only once the whole file has arrived. */
    public static Path download(String url, Path target, Duration timeout) throws IOException {
        Files.createDirectories(target.toAbsolutePath().getParent());
        Path part = target.resolveSibling(target.getFileName() + ".part");
        HttpResponse<Path> response = send(request(url, timeout, Map.of()), HttpResponse.BodyHandlers.ofFile(part));
        if (response.statusCode() != 200) {
            Files.deleteIfExists(part);
            check(url, response.statusCode());
        }
        return Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
    }

    public static HttpResponse<String> post(String url, Map<String, String> headers, byte[] body, Duration timeout)
            throws IOException {
        var builder = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("User-Agent", "chicagoland-commuter")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        headers.forEach(builder::header);
        return send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest request(String url, Duration timeout, Map<String, String> headers) {
        var builder = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("User-Agent", "chicagoland-commuter");
        headers.forEach(builder::header);
        return builder.build();
    }

    private static <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException {
        try {
            return CLIENT.send(request, handler);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    private static void check(String url, int status) throws IOException {
        if (status != 200) {
            // Leave out the query string: it can hold an API key
            throw new IOException("HTTP " + status + " from " + url.replaceAll("\\?.*", ""));
        }
    }
}
