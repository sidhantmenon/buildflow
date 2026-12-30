package com.buildflow.api.repository;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.buildflow.api.model.OutboxMessage;

public interface OutboxRepository extends JpaRepository<OutboxMessage, Long> {
    /** The oldest 100 messages not sent yet. */
    List<OutboxMessage> findTop100BySentAtIsNullOrderByIdAsc();

    /** Tick off messages RabbitMQ has confirmed */
    @Transactional
    @Modifying
    @Query("UPDATE OutboxMessage o SET o.sentAt = :now WHERE o.id IN :ids")
    int markSent(@Param("ids") List<Long> ids, @Param("now") Instant now);
}
