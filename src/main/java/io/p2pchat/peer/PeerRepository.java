package io.p2pchat.peer;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

interface PeerRepository extends JpaRepository<Peer, String> {

    @Transactional
    long deleteByIssuedAtLessThan(long issuedAt);
}
