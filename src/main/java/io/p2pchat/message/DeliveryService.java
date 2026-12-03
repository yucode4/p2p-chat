package io.p2pchat.message;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

import io.p2pchat.auth.AuthService;
import io.p2pchat.config.P2pProperties;
import io.p2pchat.identity.NodeIdentityService;
import io.p2pchat.peer.Peer;
import io.p2pchat.peer.PeerClient;
import io.p2pchat.peer.PeerOnlineEvent;
import io.p2pchat.peer.PeerService;
import io.p2pchat.protocol.DeliveryReceipt;

/**
 * Drains the outbox. Sending a message only writes a PENDING row; everything here runs on
 * background threads, so an unreachable peer never blocks the user.
 *
 * <p>Messages to one peer are delivered oldest-first by a single worker at a time. When an
 * attempt fails for a retryable reason the whole queue for that peer backs off exponentially
 * (it is the peer that is down, not the message). The queue is retried immediately when the
 * peer is heard from again, and messages older than the retry window are marked FAILED.
 * Retries may reach the recipient more than once; the recipient de-duplicates by message id.
 */
@Service
public class DeliveryService {

    private static final Logger log = LoggerFactory.getLogger(DeliveryService.class);

    private final MessageRepository messages;
    private final PeerService peers;
    private final PeerClient client;
    private final NodeIdentityService identity;
    private final AuthService auth;
    private final P2pProperties properties;
    private final ThreadPoolTaskScheduler scheduler;
    private final Set<String> peersInFlight = ConcurrentHashMap.newKeySet();

    public DeliveryService(MessageRepository messages, PeerService peers, PeerClient client,
                           NodeIdentityService identity, AuthService auth, P2pProperties properties,
                           ThreadPoolTaskScheduler p2pScheduler) {
        this.messages = messages;
        this.peers = peers;
        this.client = client;
        this.identity = identity;
        this.auth = auth;
        this.properties = properties;
        this.scheduler = p2pScheduler;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        scheduler.scheduleWithFixedDelay(this::pollOutbox, properties.deliveryPollInterval());
    }

    @EventListener
    void onPeerOnline(PeerOnlineEvent event) {
        flush(event.nodeId());
    }

    /** Retries everything queued for a peer right away, ignoring any backoff in progress. */
    public void flush(String peerId) {
        if (messages.reschedule(peerId, Message.Status.PENDING, Instant.now()) > 0) {
            trigger(peerId);
        }
    }

    /** Requests an asynchronous delivery run for one peer. Returns immediately. */
    public void trigger(String peerId) {
        scheduler.execute(() -> deliverQueue(peerId));
    }

    private void pollOutbox() {
        try {
            if (auth.hasActiveSession()) {
                messages.findPeersWithDueMessages(Message.Status.PENDING, Instant.now()).forEach(this::trigger);
            }
        } catch (RuntimeException e) {
            log.warn("Outbox poll failed: {}", e.getClass().getSimpleName());
        }
    }

    private void deliverQueue(String peerId) {
        if (!peersInFlight.add(peerId)) {
            return; // another worker is already draining this peer's queue
        }
        try {
            // A logged-out node sends nothing; its outbox simply waits for the next login.
            if (!auth.hasActiveSession()) {
                return;
            }
            Optional<Peer> peer = peers.find(peerId);
            if (peer.isEmpty()) {
                return;
            }
            for (Message message : messages.findByPeerIdAndStatusOrderBySentAtAscIdAsc(peerId,
                    Message.Status.PENDING)) {
                if (!attempt(message, peer.get())) {
                    break;
                }
            }
        } catch (RuntimeException e) {
            log.warn("Delivery run for peer {} failed: {}", peerId, e.getClass().getSimpleName());
        } finally {
            peersInFlight.remove(peerId);
        }
    }

    /** @return true to continue with the next queued message, false to stop and back off */
    private boolean attempt(Message message, Peer peer) {
        if (isExpired(message)) {
            message.markFailed("recipient unreachable for too long");
            messages.save(message);
            log.warn("Message {} expired undelivered", message.getId());
            return true;
        }
        try {
            DeliveryReceipt receipt = client.deliver(peer.getAddress(), identity.signEnvelope(
                    message.getId(), message.getRecipientId(), message.getSentAt(), message.getBody()));
            if (receipt == null || !receipt.isValidFor(message.getId(), identity.nodeId(), peer.getNodeId(),
                    peer.getPublicKey())) {
                throw new IllegalStateException("invalid delivery receipt");
            }
            message.markDelivered();
            messages.save(message);
            log.info("Message {} delivered to {}", message.getId(), peer.getNodeId());
            return true;
        } catch (PeerClient.RejectedException e) {
            message.markFailed(e.getMessage());
            messages.save(message);
            log.warn("Message {} was rejected by {}", message.getId(), peer.getNodeId());
            return true;
        } catch (RuntimeException e) {
            message.recordFailedAttempt("recipient unavailable");
            messages.save(message);
            Duration backoff = backoff(message.getAttempts());
            messages.reschedule(peer.getNodeId(), Message.Status.PENDING, Instant.now().plus(backoff));
            log.info("Delivery to {} failed ({}); retrying in {} ms", peer.getNodeId(),
                    e.getClass().getSimpleName(), backoff.toMillis());
            return false;
        }
    }

    private boolean isExpired(Message message) {
        return message.getSentAt() < System.currentTimeMillis() - properties.messageMaxAge().toMillis();
    }

    private Duration backoff(int attempts) {
        long initial = properties.retryInitialBackoff().toMillis();
        long max = properties.retryMaxBackoff().toMillis();
        long delay = initial << Math.min(Math.max(attempts - 1, 0), 20);
        return Duration.ofMillis(Math.min(delay, max));
    }
}
