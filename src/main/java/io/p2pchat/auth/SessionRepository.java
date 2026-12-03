package io.p2pchat.auth;

import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

interface SessionRepository extends JpaRepository<Session, String> {

    boolean existsByExpiresAtAfter(Instant now);

    @Transactional
    long deleteByExpiresAtBefore(Instant now);
}
