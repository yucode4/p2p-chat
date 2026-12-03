package io.p2pchat.identity;

import org.springframework.data.jpa.repository.JpaRepository;

interface NodeIdentityRepository extends JpaRepository<NodeIdentity, Integer> {
}
