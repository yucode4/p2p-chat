package io.p2pchat.peer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

import io.p2pchat.auth.AuthService;
import io.p2pchat.auth.UserSignedInEvent;
import io.p2pchat.config.P2pProperties;
import io.p2pchat.identity.NodeIdentityService;
import io.p2pchat.protocol.GossipMessage;
import io.p2pchat.protocol.PeerDescriptor;

/**
 * Peer discovery and failure detection by push-pull gossip.
 *
 * <p>On start the node announces itself to its seeds and to every peer it remembers from
 * before the restart. After that, each round it exchanges full membership lists with a few
 * random peers. A new node therefore only needs the address of any one existing member, and
 * knowledge of it spreads to everyone within a few rounds. Seeds are just initial contacts:
 * once a node knows some live peers it no longer depends on them.
 *
 * <p>A node takes part only while its owner is signed in. Otherwise it stays silent and
 * refuses inbound gossip, so it is invisible to nodes that never met it and offline to those
 * that did. Signing in announces it to every known peer and seed at once.
 */
@Service
public class GossipService {

    private static final Logger log = LoggerFactory.getLogger(GossipService.class);

    private final PeerService peers;
    private final PeerClient client;
    private final NodeIdentityService identity;
    private final AuthService auth;
    private final P2pProperties properties;
    private final ThreadPoolTaskScheduler scheduler;

    public GossipService(PeerService peers, PeerClient client, NodeIdentityService identity, AuthService auth,
                         P2pProperties properties, ThreadPoolTaskScheduler p2pScheduler) {
        this.peers = peers;
        this.client = client;
        this.identity = identity;
        this.auth = auth;
        this.properties = properties;
        this.scheduler = p2pScheduler;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        log.info("Node {} reachable at {}", identity.nodeId(), identity.address());
        scheduler.execute(() -> runRound(true));
        scheduler.scheduleWithFixedDelay(() -> runRound(false),
                Instant.now().plus(properties.gossipInterval()), properties.gossipInterval());
    }

    /** Goes online as soon as the owner signs in, instead of waiting for the next round. */
    @EventListener
    void onUserSignedIn(UserSignedInEvent event) {
        scheduler.execute(() -> runRound(true));
    }

    /** True only while the owner is signed in. */
    public boolean isParticipating() {
        return auth.hasActiveSession();
    }

    private void runRound(boolean contactEveryone) {
        try {
            if (!isParticipating()) {
                return;
            }
            peers.pruneExpired();
            List<Peer> known = new ArrayList<>(peers.all());
            Collections.shuffle(known);
            long online = known.stream().filter(peer -> peer.getStatus() == Peer.Status.ONLINE).count();

            // address -> node id we expect to find there (null for seeds, whose id is not yet known)
            Map<String, String> targets = new LinkedHashMap<>();
            int limit = contactEveryone ? known.size() : Math.min(properties.gossipFanout(), known.size());
            known.subList(0, limit).forEach(peer -> targets.put(peer.getAddress(), peer.getNodeId()));

            // Fall back to seeds whenever we are poorly connected, e.g. first start or after a partition.
            if (contactEveryone || online < properties.gossipFanout()) {
                String self = identity.address();
                for (String seed : properties.seeds()) {
                    String address = normalize(seed);
                    boolean alreadyKnown = known.stream().anyMatch(peer -> peer.getAddress().equals(address));
                    if (!address.isEmpty() && !address.equals(self) && !alreadyKnown) {
                        targets.putIfAbsent(address, null);
                    }
                }
            }
            targets.forEach(this::exchange);
        } catch (RuntimeException e) {
            log.warn("Gossip round failed: {}", e.getClass().getSimpleName());
        }
    }

    /** Contacts an address the local user supplied. Returns whether a valid node answered. */
    public boolean connect(String address) {
        String normalized = normalize(address);
        return PeerService.isRoutable(normalized) && exchange(normalized, null);
    }

    private boolean exchange(String address, String expectedNodeId) {
        try {
            GossipMessage reply = client.gossip(address,
                    new GossipMessage(identity.selfDescriptor(), peers.knownDescriptors()));
            if (reply == null || reply.sender() == null || !reply.sender().hasValidSignature()) {
                throw new IllegalStateException("invalid gossip reply");
            }
            handle(reply);
            if (expectedNodeId != null && !expectedNodeId.equals(reply.sender().nodeId())) {
                // A different node now answers at this address; the one we expected is gone.
                peers.markOffline(expectedNodeId);
            }
            return true;
        } catch (RuntimeException e) {
            log.debug("Gossip with {} failed: {}", address, e.getClass().getSimpleName());
            if (expectedNodeId != null) {
                peers.markOffline(expectedNodeId);
            }
            return false;
        }
    }

    /**
     * Merges a gossip message received from (or returned by) another node.
     *
     * @return false if the sender's own descriptor could not be accepted
     */
    public boolean handle(GossipMessage message) {
        PeerDescriptor sender = message.sender();
        if (peers.merge(sender) == PeerService.MergeResult.REJECTED) {
            return false;
        }
        peers.markOnline(sender.nodeId());
        if (message.peers() != null) {
            message.peers().stream().limit(properties.maxMembers() * 2L).forEach(peers::merge);
        }
        return true;
    }

    public GossipMessage localView() {
        return new GossipMessage(identity.selfDescriptor(), peers.knownDescriptors());
    }

    private static String normalize(String address) {
        return address == null ? "" : address.strip().replaceAll("/+$", "");
    }
}
