package io.p2pchat.peer;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import io.p2pchat.common.ApiException;
import io.p2pchat.protocol.GossipMessage;
import jakarta.validation.Valid;

/** Inbound membership exchange from other nodes. */
@RestController
public class P2pGossipController {

    private final GossipService gossip;

    public P2pGossipController(GossipService gossip) {
        this.gossip = gossip;
    }

    @PostMapping("/p2p/gossip")
    GossipMessage exchange(@Valid @RequestBody GossipMessage message) {
        if (!gossip.isParticipating()) {
            // Owner not signed in: the node is offline, so it neither reveals itself nor relays.
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "node owner is not signed in");
        }
        if (!gossip.handle(message)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "peer descriptor rejected");
        }
        return gossip.localView();
    }
}
