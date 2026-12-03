package io.p2pchat.peer;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import io.p2pchat.config.P2pProperties;
import io.p2pchat.identity.NodeIdentityService;
import io.p2pchat.protocol.PeerDescriptor;

/**
 * The routing table. Every write goes through {@link #merge}, which only ever accepts a
 * descriptor signed by the node it describes, so no peer can redirect another peer's traffic.
 * Methods are synchronized because gossip threads and request threads update the same rows.
 */
@Service
public class PeerService {

    public enum MergeResult { ACCEPTED, UNCHANGED, REJECTED }

    private static final Logger log = LoggerFactory.getLogger(PeerService.class);
    private static final long MAX_CLOCK_SKEW_MILLIS = Duration.ofMinutes(5).toMillis();

    private final PeerRepository peers;
    private final NodeIdentityService identity;
    private final P2pProperties properties;
    private final ApplicationEventPublisher events;

    public PeerService(PeerRepository peers, NodeIdentityService identity, P2pProperties properties,
                       ApplicationEventPublisher events) {
        this.peers = peers;
        this.identity = identity;
        this.properties = properties;
        this.events = events;
    }

    public synchronized MergeResult merge(PeerDescriptor descriptor) {
        if (descriptor == null || !descriptor.hasValidSignature() || !isRoutable(descriptor.address())
                || descriptor.displayName().length() > 64 || descriptor.signature().length() > 256
                || descriptor.publicKey().length() > 512) {
            return MergeResult.REJECTED;
        }
        if (descriptor.nodeId().equals(identity.nodeId())) {
            return MergeResult.UNCHANGED;
        }
        long now = System.currentTimeMillis();
        if (descriptor.issuedAt() > now + MAX_CLOCK_SKEW_MILLIS || isExpired(descriptor.issuedAt(), now)) {
            return MergeResult.REJECTED;
        }

        Optional<Peer> existing = peers.findById(descriptor.nodeId());
        if (existing.isPresent()) {
            Peer peer = existing.get();
            if (descriptor.issuedAt() <= peer.getIssuedAt()) {
                return MergeResult.UNCHANGED;
            }
            peer.apply(descriptor);
            peers.save(peer);
            return MergeResult.ACCEPTED;
        }
        if (peers.count() >= properties.maxMembers() - 1) {
            log.warn("Network is at its {}-member limit; ignoring new peer {}", properties.maxMembers(),
                    descriptor.nodeId());
            return MergeResult.REJECTED;
        }
        peers.save(new Peer(descriptor));
        log.info("Discovered peer {}", descriptor.nodeId());
        return MergeResult.ACCEPTED;
    }

    public synchronized void markOnline(String nodeId) {
        peers.findById(nodeId).ifPresent(peer -> {
            boolean wasOnline = peer.getStatus() == Peer.Status.ONLINE;
            peer.markOnline();
            peers.save(peer);
            if (!wasOnline) {
                log.info("Peer {} is online", nodeId);
                events.publishEvent(new PeerOnlineEvent(nodeId));
            }
        });
    }

    public synchronized void markOffline(String nodeId) {
        peers.findById(nodeId).filter(peer -> peer.getStatus() != Peer.Status.OFFLINE).ifPresent(peer -> {
            peer.markOffline();
            peers.save(peer);
            log.info("Peer {} is offline", nodeId);
        });
    }

    /** Forgets nodes that have not re-issued their descriptor for a long time, freeing member slots. */
    public synchronized void pruneExpired() {
        long removed = peers.deleteByIssuedAtLessThan(
                System.currentTimeMillis() - properties.peerExpiry().toMillis());
        if (removed > 0) {
            log.info("Pruned {} expired peer(s)", removed);
        }
    }

    public List<Peer> all() {
        return peers.findAll();
    }

    public Optional<Peer> find(String nodeId) {
        return peers.findById(nodeId);
    }

    public List<PeerDescriptor> knownDescriptors() {
        return peers.findAll().stream().map(Peer::toDescriptor).toList();
    }

    private boolean isExpired(long issuedAt, long now) {
        return issuedAt < now - properties.peerExpiry().toMillis();
    }

    /** Peer addresses become outbound HTTP targets, so only plain http(s) origins are accepted. */
    static boolean isRoutable(String address) {
        if (address == null || address.length() > 255) {
            return false;
        }
        try {
            URI uri = new URI(address);
            String scheme = uri.getScheme();
            return ("http".equals(scheme) || "https".equals(scheme))
                    && uri.getHost() != null
                    && uri.getUserInfo() == null
                    && uri.getQuery() == null
                    && uri.getFragment() == null
                    && (uri.getPath() == null || uri.getPath().isEmpty());
        } catch (Exception e) {
            return false;
        }
    }
}
