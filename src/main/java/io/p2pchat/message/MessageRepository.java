package io.p2pchat.message;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface MessageRepository extends JpaRepository<Message, String> {

    /** Newest first; callers reverse the page for display. */
    List<Message> findByPeerIdOrderBySentAtDescIdDesc(String peerId, Pageable page);

    List<Message> findByPeerIdAndStatusOrderBySentAtAscIdAsc(String peerId, Message.Status status);

    @Query("select distinct m.peerId from Message m where m.status = :status and m.nextAttemptAt <= :now")
    List<String> findPeersWithDueMessages(@Param("status") Message.Status status, @Param("now") Instant now);

    @Transactional
    @Modifying
    @Query("update Message m set m.nextAttemptAt = :at where m.peerId = :peerId and m.status = :status")
    int reschedule(@Param("peerId") String peerId, @Param("status") Message.Status status,
                   @Param("at") Instant at);
}
