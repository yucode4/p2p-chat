package io.p2pchat.message;

import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

/**
 * One row per message, for both directions. Outbound rows double as the delivery outbox;
 * the primary key (the sender-generated message id) is what makes inbound delivery idempotent.
 */
@Entity
@Table(name = "messages")
public class Message implements Persistable<String> {

    public enum Direction { INBOUND, OUTBOUND }

    public enum Status {
        /** Outbound, waiting for (another) delivery attempt. */
        PENDING,
        /** Outbound, acknowledged by the recipient with a valid signed receipt. */
        DELIVERED,
        /** Outbound, given up: rejected by the recipient or older than the retry window. */
        FAILED,
        /** Inbound, verified and stored. */
        RECEIVED
    }

    @Id
    @Column(length = 36)
    private String id;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private Direction direction;

    /** The other party of the conversation, whichever direction the message travelled. */
    @Column(name = "peer_id", nullable = false, length = 64)
    private String peerId;

    @Column(name = "sender_id", nullable = false, length = 64)
    private String senderId;

    @Column(name = "recipient_id", nullable = false, length = 64)
    private String recipientId;

    @Column(nullable = false, length = 4000)
    private String body;

    /** Sender's clock, epoch millis. Part of the signed payload. */
    @Column(name = "sent_at", nullable = false)
    private long sentAt;

    @Column(nullable = false, length = 256)
    private String signature;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    /** When an outbound message was acknowledged, or an inbound one was received. */
    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "last_error")
    private String lastError;

    @Transient
    private boolean isNew = true;

    protected Message() {
    }

    private Message(String id, Direction direction, String peerId, String senderId, String recipientId,
                    String body, long sentAt, String signature, Status status) {
        this.id = id;
        this.direction = direction;
        this.peerId = peerId;
        this.senderId = senderId;
        this.recipientId = recipientId;
        this.body = body;
        this.sentAt = sentAt;
        this.signature = signature;
        this.status = status;
    }

    static Message outbound(String id, String senderId, String recipientId, String body, long sentAt,
                            String signature) {
        Message message = new Message(id, Direction.OUTBOUND, recipientId, senderId, recipientId, body, sentAt,
                signature, Status.PENDING);
        message.nextAttemptAt = Instant.now();
        return message;
    }

    static Message inbound(String id, String senderId, String recipientId, String body, long sentAt,
                           String signature) {
        Message message = new Message(id, Direction.INBOUND, senderId, senderId, recipientId, body, sentAt,
                signature, Status.RECEIVED);
        message.completedAt = Instant.now();
        return message;
    }

    void markDelivered() {
        this.status = Status.DELIVERED;
        this.completedAt = Instant.now();
        this.nextAttemptAt = null;
        this.lastError = null;
    }

    void markFailed(String reason) {
        this.status = Status.FAILED;
        this.nextAttemptAt = null;
        this.lastError = reason;
    }

    void recordFailedAttempt(String reason) {
        this.attempts++;
        this.lastError = reason;
    }

    /** Assigned ids would otherwise make Spring Data merge (and overwrite) instead of insert. */
    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }

    @Override
    public String getId() {
        return id;
    }

    public Direction getDirection() {
        return direction;
    }

    public String getPeerId() {
        return peerId;
    }

    public String getSenderId() {
        return senderId;
    }

    public String getRecipientId() {
        return recipientId;
    }

    public String getBody() {
        return body;
    }

    public long getSentAt() {
        return sentAt;
    }

    public String getSignature() {
        return signature;
    }

    public Status getStatus() {
        return status;
    }

    public int getAttempts() {
        return attempts;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public String getLastError() {
        return lastError;
    }
}
