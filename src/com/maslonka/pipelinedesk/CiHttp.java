package com.maslonka.pipelinedesk;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.io.HttpRequests;
import com.intellij.util.io.RequestBuilder;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/** JSON over the IDE's HTTP stack, which applies its proxy and certificate settings. */
final class CiHttp {
    interface Token {
        String get() throws CiException;

        /** The server did not accept it. */
        default void refused() {
        }
    }

    private final Token token;

    CiHttp(Token token) {
        this.token = token;
    }

    JsonElement json(String url) throws CiException {
        return json(url, null);
    }

    /** Sends {@code body} with POST unless it is null. */
    JsonElement json(String url, JsonElement body) throws CiException {
        try {
            return JsonParser.parseString(text(url, body, "application/json"));
        } catch (JsonParseException e) {
            // Typically the login page of a proxy or a VPN.
            throw new CiException(URI.create(url).getHost() + " did not answer with JSON. Check the proxy or VPN.", e);
        }
    }

    void post(String url, JsonElement body) throws CiException {
        text(url, body, "application/json");
    }

    String text(String url, String accept) throws CiException {
        return text(url, null, accept);
    }

    /** Writes next to the target first, so a broken download does not leave half a file or damage the old one. {@code indicator} may be null. */
    void download(String url, Path target, ProgressIndicator indicator) throws CiException {
        send(url, null, "*/*", it -> {
            Path part = Files.createTempFile(target.toAbsolutePath().getParent(), target.getFileName().toString(), ".part");
            try {
                it.saveToFile(part, indicator);
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(part);
            }
            return null;
        });
    }

    private String text(String url, JsonElement body, String accept) throws CiException {
        return send(url, body, accept, it -> {
            if (body != null) it.write(body.toString());
            return it.readString();
        });
    }

    private <T> T send(String url, JsonElement body, String accept, HttpRequests.RequestProcessor<T> read) throws CiException {
        String authorization = "Bearer " + token.get();
        String host = URI.create(url).getHost();
        RequestBuilder request = body == null ? HttpRequests.request(url) : HttpRequests.post(url, "application/json");
        try {
            return request.accept(accept)
                .productNameAsUserAgent()
                .isReadResponseOnError(true)
                // The tuner runs again after a redirect, and the token must not leave the server.
                .tuner(it -> {
                    if (it.getURL().getHost().equals(host)) it.setRequestProperty("Authorization", authorization);
                })
                .connect(read);
        } catch (HttpRequests.HttpStatusException e) {
            if (e.getStatusCode() == 401) token.refused();
            throw new CiException(errorMessage(e.getStatusCode(), String.valueOf(e.getMessage())), e, e.getStatusCode());
        } catch (IOException e) {
            throw new CiException("Cannot reach " + host + ": " + e.getMessage(), e);
        }
    }

    /** Makes the calls at the same time and fails when one of them does. */
    static <T> List<T> all(List<Callable<T>> calls) throws CiException {
        try {
            List<T> results = new ArrayList<>();
            for (Future<T> result : AppExecutorUtil.getAppExecutorService().invokeAll(calls)) results.add(result.get());
            return results;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof CiException failure) throw failure;
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            throw new CiException("Interrupted", e);
        }
    }

    static String errorMessage(int status, String body) {
        String detail = null;
        try {
            if (JsonParser.parseString(body) instanceof JsonObject json) detail = Json.string(json, "message", Json.string(json, "error"));
        } catch (JsonParseException _) {
            // Not from the API, the text itself has to do.
        }
        if (detail == null) detail = body.substring(0, Math.min(200, body.length()));
        return status == 401 ? "The server rejected your IDE account. Log in again in Settings. (" + detail + ")" : detail + " (HTTP " + status + ")";
    }

    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
