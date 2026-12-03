package io.p2pchat;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import io.p2pchat.auth.UserAccount;
import io.p2pchat.auth.UserAccountRepository;

/** Local authentication and protection of the user-facing API. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuthenticationTest {

    private final TestNode node = new TestNode("alice", "");

    @BeforeAll
    void startNode() {
        node.start();
        assertThat(node.get("/api/auth/status", null).body().get("registered").asBoolean()).isFalse();
        node.register();
    }

    @AfterAll
    void stopNode() {
        node.stop();
    }

    @Test
    void protectedEndpointsRejectAnonymousRequests() {
        assertThat(node.get("/api/node", null).status()).isEqualTo(401);
        assertThat(node.get("/api/peers", null).status()).isEqualTo(401);
        assertThat(node.get("/api/messages?peerId=abc", null).status()).isEqualTo(401);
        assertThat(node.get("/api/auth/me", null).status()).isEqualTo(401);
        assertThat(node.post("/api/messages", Map.of("recipientId", "abc", "body", "hi"), null).status())
                .isEqualTo(401);
        assertThat(node.post("/api/peers", Map.of("address", "http://localhost:1"), null).status()).isEqualTo(401);
        assertThat(node.post("/api/auth/logout", null, null).status()).isEqualTo(401);
    }

    @Test
    void protectedEndpointsRejectUnknownTokens() {
        assertThat(node.get("/api/peers", "not-a-real-token").status()).isEqualTo(401);
        assertThat(node.get("/api/node", "").status()).isEqualTo(401);
    }

    @Test
    void unlistedRoutesAreNotExposed() {
        assertThat(node.get("/actuator/env", null).status()).isEqualTo(401);
        assertThat(node.get("/actuator/health", null).status()).isEqualTo(200);
    }

    @Test
    void loginGrantsAccessAndLogoutRevokesIt() {
        node.login();
        String token = node.token;

        TestNode.Response me = node.get("/api/auth/me", token);
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.body().get("username").asText()).isEqualTo("alice");
        assertThat(node.get("/api/peers", token).status()).isEqualTo(200);

        assertThat(node.post("/api/auth/logout", null, token).status()).isEqualTo(204);

        assertThat(node.get("/api/auth/me", token).status()).isEqualTo(401);
        assertThat(node.get("/api/peers", token).status()).isEqualTo(401);
    }

    @Test
    void signingInAgainReplacesThePreviousSession() {
        node.login();
        String first = node.token;
        node.login();
        String second = node.token;
        assertThat(first).isNotEqualTo(second);

        // A node has one owner and one session, so an abandoned token cannot keep it online.
        assertThat(node.get("/api/auth/me", first).status()).isEqualTo(401);
        assertThat(node.get("/api/auth/me", second).status()).isEqualTo(200);

        assertThat(node.post("/api/auth/logout", null, second).status()).isEqualTo(204);
        assertThat(node.get("/api/auth/me", second).status()).isEqualTo(401);
    }

    @Test
    void wrongCredentialsAreRejectedWithoutDetail() {
        TestNode.Response wrongPassword = node.post("/api/auth/login", node.credentials("wrong-password"), null);
        TestNode.Response wrongUser = node.post("/api/auth/login",
                Map.of("username", "mallory", "password", TestNode.PASSWORD), null);

        assertThat(wrongPassword.status()).isEqualTo(401);
        assertThat(wrongUser.status()).isEqualTo(401);
        // Same answer either way, so the response does not reveal which usernames exist.
        assertThat(wrongPassword.body()).isEqualTo(wrongUser.body());
    }

    @Test
    void nodeAcceptsOnlyOneAccount() {
        TestNode.Response second = node.post("/api/auth/register",
                Map.of("username", "mallory", "password", "another-password"), null);
        assertThat(second.status()).isEqualTo(409);
    }

    @Test
    void weakPasswordsAreRejected() {
        TestNode fresh = new TestNode("bob", "");
        fresh.start();
        try {
            assertThat(fresh.post("/api/auth/register", fresh.credentials("short"), null).status()).isEqualTo(400);
            assertThat(fresh.get("/api/auth/status", null).body().get("registered").asBoolean()).isFalse();
        } finally {
            fresh.stop();
        }
    }

    @Test
    void passwordsAreStoredHashedAndNeverReturned() {
        UserAccount account = node.bean(UserAccountRepository.class).findByUsername("alice").orElseThrow();
        assertThat(account.getPasswordHash()).startsWith("$2").doesNotContain(TestNode.PASSWORD);

        TestNode.Response login = node.post("/api/auth/login", node.credentials(TestNode.PASSWORD), null);
        assertThat(login.body().toString()).doesNotContain(account.getPasswordHash(), TestNode.PASSWORD);
    }
}
