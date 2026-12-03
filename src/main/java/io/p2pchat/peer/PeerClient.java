package io.p2pchat.peer;

import java.net.URI;
import java.util.Set;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import io.p2pchat.protocol.DeliveryReceipt;
import io.p2pchat.protocol.GossipMessage;
import io.p2pchat.protocol.MessageEnvelope;

/** Outbound side of the node-to-node protocol. */
@Component
public class PeerClient {

    /** The remote node understood the message and refused it; retrying cannot help. */
    public static class RejectedException extends RuntimeException {
        public RejectedException(int status) {
            super("rejected by peer (HTTP " + status + ")");
        }
    }

    private static final Set<Integer> PERMANENT_REJECTIONS = Set.of(400, 403, 409, 413, 422);

    private final RestClient restClient;

    public PeerClient(RestClient peerRestClient) {
        this.restClient = peerRestClient;
    }

    public GossipMessage gossip(String address, GossipMessage message) {
        return restClient.post()
                .uri(URI.create(address + "/p2p/gossip"))
                .contentType(MediaType.APPLICATION_JSON)
                .body(message)
                .retrieve()
                .body(GossipMessage.class);
    }

    /**
     * @throws RejectedException if the peer permanently refused the message
     * @throws RuntimeException  for anything worth retrying (unreachable, timeout, 5xx, busy)
     */
    public DeliveryReceipt deliver(String address, MessageEnvelope envelope) {
        try {
            return restClient.post()
                    .uri(URI.create(address + "/p2p/messages"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(envelope)
                    .retrieve()
                    .body(DeliveryReceipt.class);
        } catch (HttpClientErrorException e) {
            if (PERMANENT_REJECTIONS.contains(e.getStatusCode().value())) {
                throw new RejectedException(e.getStatusCode().value());
            }
            throw e;
        }
    }
}
