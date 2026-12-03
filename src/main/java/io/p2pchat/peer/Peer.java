package io.p2pchat.peer;

import java.time.Instant;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import io.p2pchat.protocol.PeerDescriptor;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Routing-table entry: the latest verified descriptor of another node plus this node's
 * own, purely local view of whether that node is reachable.
 */
@Entity
@Table(name = "peers")
public class Peer {

    public enum Status { UNKNOWN, ONLINE, OFFLINE }

    @Id
    @Column(name = "node_id", length = 64)
    private String nodeId;

    @Column(name = "public_key", nullable = false, length = 512)
    private String publicKey;

    @Column(nullable = false)
    private String address;

    @Column(name = "display_name", nullable = false, length = 64)
    private String displayName;

    @Column(name = "issued_at", nullable = false)
    private long issuedAt;

    @Column(nullable = false, length = 256)
    private String signature;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Peer() {
    }

    Peer(PeerDescriptor descriptor) {
        this.nodeId = descriptor.nodeId();
        this.status = Status.UNKNOWN;
        this.createdAt = Instant.now();
        apply(descriptor);
    }

    void apply(PeerDescriptor descriptor) {
        this.publicKey = descriptor.publicKey();
        this.address = descriptor.address();
        this.displayName = descriptor.displayName();
        this.issuedAt = descriptor.issuedAt();
        this.signature = descriptor.signature();
    }

    void markOnline() {
        this.status = Status.ONLINE;
        this.lastSeenAt = Instant.now();
    }

    void markOffline() {
        this.status = Status.OFFLINE;
    }

    public PeerDescriptor toDescriptor() {
        return new PeerDescriptor(nodeId, publicKey, address, displayName, issuedAt, signature);
    }

    public String getNodeId() {
        return nodeId;
    }

    public String getPublicKey() {
        return publicKey;
    }

    public String getAddress() {
        return address;
    }

    public String getDisplayName() {
        return displayName;
    }

    public long getIssuedAt() {
        return issuedAt;
    }

    public Status getStatus() {
        return status;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }
}
