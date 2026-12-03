package io.p2pchat.peer;

/** Published when a peer that was not known to be reachable is heard from again. */
public record PeerOnlineEvent(String nodeId) {
}
