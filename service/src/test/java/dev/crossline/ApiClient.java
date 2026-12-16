package dev.crossline;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Talks to the running service over HTTP the way the web app does. */
public final class ApiClient {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.shared();

    public record Reply(int status, JsonNode body) {}

    private final String base;
    public final String token;
    public final String email;

    private ApiClient(String base, String token, String email) {
        this.base = base;
        this.token = token;
        this.email = email;
    }

    public static ApiClient anonymous(int port) {
        return new ApiClient("http://localhost:" + port, null, null);
    }

    public static ApiClient register(int port) throws Exception {
        String email = UUID.randomUUID() + "@example.com";
        Reply reply = anonymous(port).send("POST", "/api/auth/register",
                "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, UUID.randomUUID()));
        if (reply.status() != 201) throw new AssertionError(reply);
        return new ApiClient("http://localhost:" + port, reply.body().get("token").asString(), email);
    }

    public Reply send(String method, String path, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (token != null) request.header("Authorization", "Bearer " + token);
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        String text = response.body();
        boolean json = response.headers().firstValue("Content-Type").orElse("").contains("json");
        return new Reply(response.statusCode(), json ? JSON.readTree(text) : null);
    }

    public Reply get(String path) throws Exception { return send("GET", path, null); }
    public Reply post(String path, String body) throws Exception { return send("POST", path, body); }
    public Reply put(String path, String body) throws Exception { return send("PUT", path, body); }
    public Reply delete(String path) throws Exception { return send("DELETE", path, null); }
}
