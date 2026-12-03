package io.p2pchat.peer;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.p2pchat.common.ApiException;
import io.p2pchat.identity.NodeIdentityService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Local user's view of this node and the network. */
@RestController
@RequestMapping("/api")
public class PeerApiController {

    public record NodeView(String nodeId, String displayName, String address) {
    }

    public record PeerView(String nodeId, String displayName, String address, Peer.Status status,
                           Instant lastSeenAt) {
    }

    public record ConnectRequest(@NotBlank @Size(max = 255) String address) {
    }

    private final PeerService peers;
    private final GossipService gossip;
    private final NodeIdentityService identity;

    public PeerApiController(PeerService peers, GossipService gossip, NodeIdentityService identity) {
        this.peers = peers;
        this.gossip = gossip;
        this.identity = identity;
    }

    @GetMapping("/node")
    NodeView node() {
        return new NodeView(identity.nodeId(), identity.displayName(), identity.address());
    }

    @GetMapping("/peers")
    List<PeerView> peers() {
        return peers.all().stream()
                .sorted(Comparator.comparing(Peer::getDisplayName).thenComparing(Peer::getNodeId))
                .map(peer -> new PeerView(peer.getNodeId(), peer.getDisplayName(), peer.getAddress(),
                        peer.getStatus(), peer.getLastSeenAt()))
                .toList();
    }

    /** Joins a network (or heals a partition) by contacting any existing member. */
    @PostMapping("/peers")
    Map<String, Boolean> connect(@Valid @RequestBody ConnectRequest request) {
        if (!gossip.connect(request.address())) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "no node answered at that address");
        }
        return Map.of("connected", true);
    }
}
