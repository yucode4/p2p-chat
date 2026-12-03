package io.p2pchat;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.p2pchat.identity.NodeIdentityService;

/**
 * A complete, independent node for tests: its own Spring context, HTTP port and database.
 * Nodes only ever talk to each other over real HTTP, exactly as separate processes would.
 * The in-memory database outlives {@link #stop()}, so {@link #start()} afterwards behaves
 * like restarting a node that kept its disk.
 */
final class TestNode {

    static final ObjectMapper JSON = new ObjectMapper();
    static final String PASSWORD = "correct-horse-battery";

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    final String name;
    final int port;
    private final String seeds;
    private final String database = "node_" + UUID.randomUUID().toString().replace("-", "");
    private ConfigurableApplicationContext context;
    private String nodeId;
    String token;

    record Response(int status, JsonNode body) {
    }

    TestNode(String name, String seeds) {
        this.name = name;
        this.seeds = seeds;
        this.port = freePort();
    }

    void start() {
        context = new SpringApplicationBuilder(P2pChatApplication.class).run(
                "--server.port=" + port,
                "--spring.datasource.url=jdbc:h2:mem:" + database + ";DB_CLOSE_DELAY=-1",
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.main.banner-mode=off",
                "--p2p.node-name=" + name,
                "--p2p.advertise-url=" + url(),
                "--p2p.seeds=" + seeds,
                "--p2p.gossip-interval=300ms",
                "--p2p.delivery-poll-interval=200ms",
                "--p2p.retry-initial-backoff=200ms",
                "--p2p.retry-max-backoff=1s",
                "--p2p.connect-timeout=500ms",
                "--p2p.read-timeout=2s");
        nodeId = bean(NodeIdentityService.class).nodeId();
    }

    void stop() {
        if (context != null) {
            context.close();
            context = null;
        }
    }

    boolean isRunning() {
        return context != null;
    }

    String url() {
        return "http://localhost:" + port;
    }

    /** Known once the node has started; still answers while the node is stopped. */
    String nodeId() {
        return nodeId;
    }

    <T> T bean(Class<T> type) {
        return context.getBean(type);
    }

    void register() {
        expect(201, post("/api/auth/register", credentials(PASSWORD), null));
    }

    void login() {
        Response response = post("/api/auth/login", credentials(PASSWORD), null);
        expect(200, response);
        token = response.body().get("token").asText();
    }

    Map<String, String> credentials(String password) {
        return Map.of("username", name, "password", password);
    }

    /** Sends a chat message through the user API and returns its id. */
    String send(TestNode recipient, String body) {
        Response response = post("/api/messages", Map.of("recipientId", recipient.nodeId(), "body", body), token);
        expect(202, response);
        return response.body().get("id").asText();
    }

    JsonNode conversationWith(String peerId) {
        Response response = get("/api/messages?peerId=" + peerId, token);
        expect(200, response);
        return response.body();
    }

    /** The stored copy of a message in the conversation with a peer, or null. */
    JsonNode message(String peerId, String messageId) {
        for (JsonNode message : conversationWith(peerId)) {
            if (message.get("id").asText().equals(messageId)) {
                return message;
            }
        }
        return null;
    }

    JsonNode peer(String nodeId) {
        Response response = get("/api/peers", token);
        expect(200, response);
        for (JsonNode peer : response.body()) {
            if (peer.get("nodeId").asText().equals(nodeId)) {
                return peer;
            }
        }
        return null;
    }

    Response get(String path, String bearer) {
        return exchange("GET", path, null, bearer);
    }

    Response post(String path, Object body, String bearer) {
        return exchange("POST", path, body, bearer);
    }

    private Response exchange(String method, String path, Object body, String bearer) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url() + path))
                    .timeout(Duration.ofSeconds(10));
            if (bearer != null) {
                request.header("Authorization", "Bearer " + bearer);
            }
            if (body == null) {
                request.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                request.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
            }
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            String text = response.body();
            JsonNode json = text == null || text.isBlank() ? JSON.nullNode() : JSON.readTree(text);
            return new Response(response.statusCode(), json);
        } catch (IOException e) {
            throw new IllegalStateException("Request to " + name + " failed: " + method + " " + path, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void expect(int status, Response response) {
        if (response.status() != status) {
            throw new AssertionError("Expected HTTP " + status + " but got " + response.status() + ": "
                    + response.body());
        }
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
