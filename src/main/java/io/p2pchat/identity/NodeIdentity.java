package io.p2pchat.identity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** The node's long-lived signing key pair. Exactly one row (id = 1) exists per database. */
@Entity
@Table(name = "node_identity")
public class NodeIdentity {

    static final int SINGLETON_ID = 1;

    @Id
    private Integer id;

    @Column(name = "node_id", nullable = false, length = 64)
    private String nodeId;

    @Column(name = "public_key", nullable = false, length = 512)
    private String publicKey;

    @Column(name = "private_key", nullable = false, length = 1024)
    private String privateKey;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected NodeIdentity() {
    }

    NodeIdentity(String nodeId, String publicKey, String privateKey) {
        this.id = SINGLETON_ID;
        this.nodeId = nodeId;
        this.publicKey = publicKey;
        this.privateKey = privateKey;
        this.createdAt = Instant.now();
    }

    String nodeId() {
        return nodeId;
    }

    String publicKey() {
        return publicKey;
    }

    String privateKey() {
        return privateKey;
    }
}
