package com.buildflow.api.model;

import java.time.Instant;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A message that must reach RabbitMQ. Saved in the same transaction as the change that needs it. */
@Entity
@Table(name = "outbox")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OutboxMessage {
    
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long jobId;

    @Column(nullable = false)
    private String routingKey;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    private Instant sentAt;

    public OutboxMessage(Long jobId, String routingKey) {
        this.jobId = jobId;
        this.routingKey = routingKey;
        this.createdAt = Instant.now();
    }
}
