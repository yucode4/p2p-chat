package io.p2pchat.protocol;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Push-pull membership exchange: the caller's own descriptor plus every descriptor it knows. */
public record GossipMessage(
        @NotNull @Valid PeerDescriptor sender,
        @NotNull @Size(max = 100) List<@NotNull @Valid PeerDescriptor> peers) {
}
