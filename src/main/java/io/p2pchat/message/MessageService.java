package io.p2pchat.message;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import io.p2pchat.auth.AuthService;
import io.p2pchat.common.ApiException;
import io.p2pchat.config.P2pProperties;
import io.p2pchat.identity.NodeIdentityService;
import io.p2pchat.peer.PeerService;
import io.p2pchat.protocol.DeliveryReceipt;
import io.p2pchat.protocol.MessageEnvelope;

@Service
public class MessageService {

    private static final Logger log = LoggerFactory.getLogger(MessageService.class);

    private final MessageRepository messages;
    private final PeerService peers;
    private final NodeIdentityService identity;
    private final AuthService auth;
    private final DeliveryService delivery;
    private final P2pProperties properties;

    public MessageService(MessageRepository messages, PeerService peers, NodeIdentityService identity,
                          AuthService auth, DeliveryService delivery, P2pProperties properties) {
        this.messages = messages;
        this.peers = peers;
        this.identity = identity;
        this.auth = auth;
        this.delivery = delivery;
        this.properties = properties;
    }

    /** Queues a message for delivery and returns at once; delivery happens in the background. */
    public Message send(String recipientId, String body) {
        String text = body == null ? "" : body.strip();
        if (text.isEmpty() || text.length() > properties.maxMessageLength()) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "message must be 1-" + properties.maxMessageLength() + " characters");
        }
        if (identity.nodeId().equals(recipientId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "cannot send a message to yourself");
        }
        if (recipientId == null || peers.find(recipientId).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "unknown recipient");
        }

        MessageEnvelope envelope = identity.signEnvelope(UUID.randomUUID().toString(), recipientId,
                System.currentTimeMillis(), text);
        Message message = messages.save(Message.outbound(envelope.messageId(), envelope.senderId(),
                envelope.recipientId(), envelope.body(), envelope.sentAt(), envelope.signature()));
        delivery.trigger(recipientId);
        return message;
    }

    /**
     * Accepts a message from another node. Nothing in the envelope is trusted until the
     * signature has been checked against the key the sender id is derived from.
     */
    public DeliveryReceipt receive(MessageEnvelope envelope) {
        if (!identity.nodeId().equals(envelope.recipientId())) {
            // Retryable for the sender: this address may have been taken over by a different node.
            throw new ApiException(HttpStatus.NOT_FOUND, "recipient is not at this node");
        }
        if (!envelope.hasValidSignature()) {
            log.warn("Rejected a message with an invalid sender signature");
            throw new ApiException(HttpStatus.FORBIDDEN, "sender verification failed");
        }
        if (envelope.body().length() > properties.maxMessageLength()) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "message too long");
        }
        if (!auth.hasActiveSession()) {
            // The sender keeps the message queued and retries; nothing is lost.
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "recipient is not signed in");
        }

        Optional<Message> existing = messages.findById(envelope.messageId());
        if (existing.isEmpty()) {
            try {
                messages.save(Message.inbound(envelope.messageId(), envelope.senderId(), envelope.recipientId(),
                        envelope.body(), envelope.sentAt(), envelope.signature()));
                log.info("Message {} received from {}", envelope.messageId(), envelope.senderId());
                // The sender is evidently reachable, so anything queued for it can go now.
                delivery.flush(envelope.senderId());
                return identity.signReceipt(envelope.messageId(), envelope.senderId(), false);
            } catch (DataIntegrityViolationException e) {
                // Lost a race with a concurrent delivery of the same id; fall through to the duplicate check.
                existing = messages.findById(envelope.messageId());
            }
        }
        boolean sameMessage = existing
                .filter(stored -> stored.getDirection() == Message.Direction.INBOUND)
                .filter(stored -> stored.getSenderId().equals(envelope.senderId()))
                .filter(stored -> stored.getSignature().equals(envelope.signature()))
                .isPresent();
        if (!sameMessage) {
            throw new ApiException(HttpStatus.CONFLICT, "message id already in use");
        }
        // A retry of something already stored: acknowledge again, store nothing.
        return identity.signReceipt(envelope.messageId(), envelope.senderId(), true);
    }

    /** The most recent messages exchanged with one peer, oldest first. */
    public List<Message> conversation(String peerId, int limit) {
        int size = Math.max(1, Math.min(limit, 500));
        List<Message> page = new ArrayList<>(
                messages.findByPeerIdOrderBySentAtDescIdDesc(peerId, PageRequest.of(0, size)));
        Collections.reverse(page);
        return page;
    }
}
