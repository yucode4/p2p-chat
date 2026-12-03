package io.p2pchat.identity;

import java.security.KeyPair;
import java.security.PrivateKey;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import io.p2pchat.auth.UserAccount;
import io.p2pchat.auth.UserAccountRepository;
import io.p2pchat.config.P2pProperties;
import io.p2pchat.crypto.Crypto;
import io.p2pchat.protocol.DeliveryReceipt;
import io.p2pchat.protocol.MessageEnvelope;
import io.p2pchat.protocol.PeerDescriptor;

/**
 * Owns this node's key pair and is the only place that signs anything. The key pair is
 * generated on first start and reused afterwards, so the node id survives restarts.
 */
@Service
public class NodeIdentityService {

    private static final Logger log = LoggerFactory.getLogger(NodeIdentityService.class);

    private final P2pProperties properties;
    private final Environment environment;
    private final UserAccountRepository users;
    private final String nodeId;
    private final String publicKey;
    private final PrivateKey privateKey;

    private PeerDescriptor cachedDescriptor;

    public NodeIdentityService(NodeIdentityRepository repository, P2pProperties properties,
                               Environment environment, UserAccountRepository users) {
        this.properties = properties;
        this.environment = environment;
        this.users = users;
        NodeIdentity identity = repository.findById(NodeIdentity.SINGLETON_ID)
                .orElseGet(() -> repository.save(generate()));
        this.nodeId = identity.nodeId();
        this.publicKey = identity.publicKey();
        this.privateKey = Crypto.decodePrivateKey(identity.privateKey());
        log.info("Node identity ready: {}", nodeId);
    }

    private static NodeIdentity generate() {
        KeyPair pair = Crypto.generateKeyPair();
        String publicKey = Crypto.encode(pair.getPublic().getEncoded());
        return new NodeIdentity(Crypto.fingerprint(publicKey), publicKey,
                Crypto.encode(pair.getPrivate().getEncoded()));
    }

    public String nodeId() {
        return nodeId;
    }

    public String publicKey() {
        return publicKey;
    }

    /**
     * The label peers show for this node: the configured node name, or by default the owner's
     * username. Either way it is only a label; identity is the node id.
     */
    public String displayName() {
        String configured = properties.nodeName();
        if (configured != null && !configured.isBlank()) {
            return configured.strip();
        }
        return users.findAll().stream().findFirst().map(UserAccount::getUsername).orElse("node");
    }

    /** URL other nodes should use to reach this one. */
    public String address() {
        String configured = properties.advertiseUrl();
        if (configured != null && !configured.isBlank()) {
            return configured.strip().replaceAll("/+$", "");
        }
        String port = environment.getProperty("local.server.port", environment.getProperty("server.port", "8080"));
        return "http://localhost:" + port;
    }

    /** This node's signed routing record, re-issued periodically so peers know it is still a member. */
    public synchronized PeerDescriptor selfDescriptor() {
        long now = System.currentTimeMillis();
        String address = address();
        String displayName = displayName();
        if (cachedDescriptor == null
                || !cachedDescriptor.address().equals(address)
                || !cachedDescriptor.displayName().equals(displayName)
                || now - cachedDescriptor.issuedAt() > properties.descriptorRefresh().toMillis()) {
            String signature = Crypto.sign(privateKey,
                    PeerDescriptor.signingBytes(nodeId, publicKey, address, displayName, now));
            cachedDescriptor = new PeerDescriptor(nodeId, publicKey, address, displayName, now, signature);
        }
        return cachedDescriptor;
    }

    public MessageEnvelope signEnvelope(String messageId, String recipientId, long sentAt, String body) {
        String signature = Crypto.sign(privateKey,
                MessageEnvelope.signingBytes(messageId, nodeId, recipientId, sentAt, body));
        return new MessageEnvelope(messageId, nodeId, publicKey, recipientId, sentAt, body, signature);
    }

    public DeliveryReceipt signReceipt(String messageId, String senderId, boolean duplicate) {
        String signature = Crypto.sign(privateKey, DeliveryReceipt.signingBytes(messageId, senderId, nodeId));
        return new DeliveryReceipt(messageId, nodeId, duplicate, signature);
    }
}
