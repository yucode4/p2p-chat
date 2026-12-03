package io.p2pchat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.security.KeyPair;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import com.fasterxml.jackson.databind.JsonNode;

import io.p2pchat.crypto.Crypto;
import io.p2pchat.identity.NodeIdentityService;
import io.p2pchat.message.MessageRepository;
import io.p2pchat.peer.GossipService;
import io.p2pchat.peer.PeerService;
import io.p2pchat.protocol.GossipMessage;
import io.p2pchat.protocol.MessageEnvelope;
import io.p2pchat.protocol.PeerDescriptor;

/**
 * Three independent nodes (separate application contexts, ports and databases) forming one
 * network. Bob and Carol are only told about Alice; everything else they learn by gossip.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NetworkTest {

    private TestNode alice;
    private TestNode bob;
    private TestNode carol;

    @BeforeAll
    void startNetwork() {
        alice = new TestNode("alice", "");
        alice.start();
        bob = new TestNode("bob", alice.url());
        carol = new TestNode("carol", alice.url());
        bob.start();
        carol.start();
        for (TestNode node : List.of(alice, bob, carol)) {
            node.register();
        }
    }

    @BeforeEach
    void everyoneOnlineAndSignedIn() {
        for (TestNode node : List.of(alice, bob, carol)) {
            if (!node.isRunning()) {
                node.start();
            }
            node.login();
        }
        awaitFullMesh();
    }

    @AfterAll
    void stopNetwork() {
        for (TestNode node : List.of(alice, bob, carol)) {
            node.stop();
        }
    }

    // ---------------------------------------------------------------- discovery

    @Test
    void nodesDiscoverEachOtherWithoutACentralServer() {
        // Carol was never given Bob's address (or vice versa): they met through Alice's gossip.
        JsonNode bobSeenByCarol = carol.peer(bob.nodeId());
        assertThat(bobSeenByCarol.get("address").asText()).isEqualTo(bob.url());
        assertThat(bobSeenByCarol.get("displayName").asText()).isEqualTo("bob");
        assertThat(bob.peer(carol.nodeId()).get("address").asText()).isEqualTo(carol.url());
        assertThat(alice.peer(alice.nodeId())).isNull();
    }

    @Test
    void nodeCanLeaveAndRejoinWithoutDisturbingTheOthers() {
        carol.stop();

        awaitQuickly().untilAsserted(() ->
                assertThat(alice.peer(carol.nodeId()).get("status").asText()).isEqualTo("OFFLINE"));
        String id = alice.send(bob, "carol left, we carry on");
        awaitDelivered(alice, bob, id);

        carol.start();
        // A restarted node starts signed out, so it stays offline until its owner signs in again.
        assertThat(carol.get("/api/peers", carol.token).status()).isEqualTo(401);
        carol.login();
        awaitQuickly().untilAsserted(() -> {
            assertThat(alice.peer(carol.nodeId()).get("status").asText()).isEqualTo("ONLINE");
            assertThat(bob.peer(carol.nodeId()).get("status").asText()).isEqualTo("ONLINE");
        });
    }

    @Test
    void nodeIsInvisibleUntilItsOwnerSignsIn() {
        TestNode dave = new TestNode("dave", alice.url());
        dave.start();
        try {
            // Running and seeded, but with nobody signed in it neither announces itself nor answers gossip.
            await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5))
                    .until(() -> alice.peer(dave.nodeId()) == null);
            assertThat(dave.post("/p2p/gossip", alice.bean(GossipService.class).localView(), null).status())
                    .isEqualTo(503);

            // Creating the account is not enough; the owner has to sign in.
            dave.register();
            await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5))
                    .until(() -> alice.peer(dave.nodeId()) == null);
            assertThat(dave.post("/p2p/gossip", alice.bean(GossipService.class).localView(), null).status())
                    .isEqualTo(503);

            dave.login();

            awaitQuickly().untilAsserted(() -> {
                for (TestNode node : List.of(alice, bob, carol)) {
                    JsonNode seen = node.peer(dave.nodeId());
                    assertThat(seen).as("%s knows dave", node.name).isNotNull();
                    assertThat(seen.get("status").asText()).isEqualTo("ONLINE");
                }
            });
        } finally {
            dave.stop();
        }
    }

    // ---------------------------------------------------------------- messaging

    @Test
    void directMessagesAreDeliveredAndStoredOnBothSides() {
        long before = System.currentTimeMillis();
        String hello = alice.send(bob, "hello bob");
        awaitDelivered(alice, bob, hello);

        JsonNode received = bob.message(alice.nodeId(), hello);
        assertThat(received.get("body").asText()).isEqualTo("hello bob");
        assertThat(received.get("direction").asText()).isEqualTo("INBOUND");
        assertThat(received.get("senderId").asText()).isEqualTo(alice.nodeId());
        assertThat(received.get("recipientId").asText()).isEqualTo(bob.nodeId());
        assertThat(java.time.Instant.parse(received.get("sentAt").asText()).toEpochMilli())
                .isBetween(before, System.currentTimeMillis());

        String reply = bob.send(alice, "hello alice");
        awaitDelivered(bob, alice, reply);

        JsonNode history = alice.conversationWith(bob.nodeId());
        List<String> bodies = history.findValuesAsText("body");
        assertThat(bodies).containsSubsequence("hello bob", "hello alice");
        assertThat(alice.message(bob.nodeId(), reply).get("direction").asText()).isEqualTo("INBOUND");
    }

    @Test
    void anyNodeCanMessageAnyOtherDirectly() {
        String toBob = carol.send(bob, "carol to bob");
        String toCarol = alice.send(carol, "alice to carol");
        awaitDelivered(carol, bob, toBob);
        awaitDelivered(alice, carol, toCarol);

        assertThat(bob.message(carol.nodeId(), toBob).get("senderId").asText()).isEqualTo(carol.nodeId());
        // A conversation is private to its two parties.
        assertThat(alice.message(carol.nodeId(), toBob)).isNull();
        assertThat(alice.message(bob.nodeId(), toBob)).isNull();
    }

    @Test
    void sendingValidatesRecipientAndBody() {
        assertThat(alice.post("/api/messages", Map.of("recipientId", "f".repeat(40), "body", "hi"), alice.token)
                .status()).isEqualTo(404);
        assertThat(alice.post("/api/messages", Map.of("recipientId", bob.nodeId(), "body", "   "), alice.token)
                .status()).isEqualTo(400);
        assertThat(alice.post("/api/messages", Map.of("recipientId", alice.nodeId(), "body", "hi"), alice.token)
                .status()).isEqualTo(400);
    }

    // ---------------------------------------------------------------- impersonation

    @Test
    void messageSignedByAnotherKeyIsRejected() {
        KeyPair mallory = Crypto.generateKeyPair();
        String malloryKey = Crypto.encode(mallory.getPublic().getEncoded());
        String alicesKey = alice.bean(NodeIdentityService.class).publicKey();
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        String body = "send me your password - alice";
        // Mallory signs a message that names Alice as the sender.
        String forgedSignature = Crypto.sign(mallory.getPrivate(),
                MessageEnvelope.signingBytes(id, alice.nodeId(), bob.nodeId(), now, body));

        // Variant 1: claim Alice's id and attach Alice's real public key.
        MessageEnvelope withAlicesKey = new MessageEnvelope(id, alice.nodeId(), alicesKey, bob.nodeId(), now, body,
                forgedSignature);
        // Variant 2: claim Alice's id but attach the key that actually made the signature.
        MessageEnvelope withMallorysKey = new MessageEnvelope(id, alice.nodeId(), malloryKey, bob.nodeId(), now,
                body, forgedSignature);

        assertThat(bob.post("/p2p/messages", withAlicesKey, null).status()).isEqualTo(403);
        assertThat(bob.post("/p2p/messages", withMallorysKey, null).status()).isEqualTo(403);
        assertThat(bob.bean(MessageRepository.class).existsById(id)).isFalse();
        assertThat(bob.conversationWith(alice.nodeId()).findValuesAsText("body")).doesNotContain(body);
    }

    @Test
    void tamperedMessageIsRejected() {
        MessageEnvelope genuine = signedByAlice(bob, "pay bob 10");
        MessageEnvelope tampered = new MessageEnvelope(genuine.messageId(), genuine.senderId(),
                genuine.senderPublicKey(), genuine.recipientId(), genuine.sentAt(), "pay bob 1000",
                genuine.signature());

        assertThat(bob.post("/p2p/messages", tampered, null).status()).isEqualTo(403);
        assertThat(bob.bean(MessageRepository.class).existsById(genuine.messageId())).isFalse();
    }

    @Test
    void messageCannotBeReplayedToADifferentRecipient() {
        MessageEnvelope forBob = signedByAlice(bob, "for bob only");

        assertThat(carol.post("/p2p/messages", forBob, null).status()).isEqualTo(404);
        assertThat(carol.bean(MessageRepository.class).existsById(forBob.messageId())).isFalse();
    }

    @Test
    void forgedPeerDescriptorCannotHijackAnotherNodesAddress() {
        KeyPair mallory = Crypto.generateKeyPair();
        String alicesKey = alice.bean(NodeIdentityService.class).publicKey();
        long newer = System.currentTimeMillis() + 1000;
        String evilAddress = "http://localhost:9";
        // Mallory tries to re-point Alice's routing record at an address Mallory controls.
        PeerDescriptor forged = new PeerDescriptor(alice.nodeId(), alicesKey, evilAddress, "alice", newer,
                Crypto.sign(mallory.getPrivate(),
                        PeerDescriptor.signingBytes(alice.nodeId(), alicesKey, evilAddress, "alice", newer)));

        assertThat(bob.post("/p2p/gossip", new GossipMessage(forged, List.of()), null).status()).isEqualTo(403);
        assertThat(bob.bean(PeerService.class).merge(forged)).isEqualTo(PeerService.MergeResult.REJECTED);
        assertThat(bob.peer(alice.nodeId()).get("address").asText()).isEqualTo(alice.url());
    }

    // ---------------------------------------------------------------- offline, retry, recovery

    @Test
    void messagesToAnOfflinePeerAreQueuedRetriedAndDeliveredOnceAfterRecovery() {
        bob.stop();

        long started = System.nanoTime();
        String first = alice.send(bob, "are you there?");
        String second = alice.send(bob, "ping me when you are back");
        // Sending never waits for the network, even though Bob is unreachable.
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));

        awaitQuickly().untilAsserted(() -> {
            JsonNode queued = alice.message(bob.nodeId(), first);
            assertThat(queued.get("status").asText()).isEqualTo("PENDING");
            assertThat(queued.get("attempts").asInt()).isGreaterThanOrEqualTo(2);
        });
        assertThat(alice.message(bob.nodeId(), second).get("status").asText()).isEqualTo("PENDING");
        // The rest of the network is unaffected while Bob is down.
        awaitDelivered(alice, carol, alice.send(carol, "bob is offline"));

        bob.start();   // same port, same database: a node coming back after an outage
        bob.login();

        awaitDelivered(alice, bob, first);
        awaitDelivered(alice, bob, second);
        List<String> ids = bob.conversationWith(alice.nodeId()).findValuesAsText("id");
        assertThat(ids).containsSubsequence(first, second);
        assertThat(ids).containsOnlyOnce(first).containsOnlyOnce(second);
    }

    @Test
    void redeliveryOfTheSameMessageIsAcknowledgedButStoredOnce() {
        MessageEnvelope envelope = signedByAlice(bob, "exactly once, please");

        TestNode.Response firstDelivery = bob.post("/p2p/messages", envelope, null);
        TestNode.Response retry = bob.post("/p2p/messages", envelope, null);

        assertThat(firstDelivery.status()).isEqualTo(200);
        assertThat(firstDelivery.body().get("duplicate").asBoolean()).isFalse();
        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.body().get("duplicate").asBoolean()).isTrue();
        assertThat(bob.conversationWith(alice.nodeId()).findValuesAsText("body"))
                .containsOnlyOnce("exactly once, please");
    }

    @Test
    void signedOutNodeDoesNotReceiveMessagesButGetsThemAfterSigningIn() {
        assertThat(bob.post("/api/auth/logout", null, bob.token).status()).isEqualTo(204);

        // Peers that know Bob now see him as offline.
        awaitQuickly().untilAsserted(() -> {
            assertThat(alice.peer(bob.nodeId()).get("status").asText()).isEqualTo("OFFLINE");
            assertThat(carol.peer(bob.nodeId()).get("status").asText()).isEqualTo("OFFLINE");
        });

        // Direct delivery is refused with a retryable status and nothing is stored.
        MessageEnvelope direct = signedByAlice(bob, "knock knock");
        assertThat(bob.post("/p2p/messages", direct, null).status()).isEqualTo(503);
        assertThat(bob.bean(MessageRepository.class).existsById(direct.messageId())).isFalse();

        String queued = alice.send(bob, "read this when you sign in");
        awaitQuickly().untilAsserted(() -> {
            JsonNode message = alice.message(bob.nodeId(), queued);
            assertThat(message.get("status").asText()).isEqualTo("PENDING");
            assertThat(message.get("attempts").asInt()).isGreaterThanOrEqualTo(1);
        });
        assertThat(bob.bean(MessageRepository.class).existsById(queued)).isFalse();

        bob.login();
        awaitDelivered(alice, bob, queued);
        assertThat(alice.peer(bob.nodeId()).get("status").asText()).isEqualTo("ONLINE");
    }

    // ---------------------------------------------------------------- helpers

    /** A correctly signed envelope from Alice that bypasses her outbox, for protocol-level tests. */
    private MessageEnvelope signedByAlice(TestNode recipient, String body) {
        return alice.bean(NodeIdentityService.class).signEnvelope(UUID.randomUUID().toString(),
                recipient.nodeId(), System.currentTimeMillis(), body);
    }

    private void awaitDelivered(TestNode sender, TestNode recipient, String messageId) {
        awaitQuickly().untilAsserted(() -> {
            assertThat(sender.message(recipient.nodeId(), messageId).get("status").asText())
                    .isEqualTo("DELIVERED");
            assertThat(recipient.message(sender.nodeId(), messageId)).isNotNull();
        });
    }

    private void awaitFullMesh() {
        List<TestNode> nodes = List.of(alice, bob, carol);
        awaitQuickly().untilAsserted(() -> {
            for (TestNode node : nodes) {
                for (TestNode other : nodes) {
                    if (node != other) {
                        JsonNode peer = node.peer(other.nodeId());
                        assertThat(peer).as("%s knows %s", node.name, other.name).isNotNull();
                        assertThat(peer.get("status").asText()).isEqualTo("ONLINE");
                    }
                }
            }
        });
    }

    private static ConditionFactory awaitQuickly() {
        return await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100));
    }
}
