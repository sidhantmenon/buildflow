package com.buildflow.api.messaging;

import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.buildflow.api.config.RabbitConfig;
import com.buildflow.api.model.OutboxMessage;
import com.buildflow.api.repository.OutboxRepository;

/** Sends unsent outbox rows to RabbitMQ and marks them sent only after RabbitMQ confirms. */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxRepository outboxRepository;
    private final RabbitTemplate rabbitTemplate;

    public OutboxRelay(OutboxRepository outboxRepository, RabbitTemplate rabbitTemplate) {
        this.outboxRepository = outboxRepository;
        this.rabbitTemplate = rabbitTemplate;
    }

    @Scheduled(fixedDelayString = "${outbox.poll-interval-ms:500}")
    public void sendPending() {
        List<OutboxMessage> batch = outboxRepository.findTop100BySentAtIsNullOrderByIdAsc();
        if (batch.isEmpty()) {
            return;
        }

        try {
            // One channel for the whole batch, then wait until RabbitMQ confirms every message
            rabbitTemplate.invoke(ops -> {
                for (OutboxMessage m : batch) {
                    ops.convertAndSend(RabbitConfig.EXCHANGE, m.getRoutingKey(), m.getJobId().toString());
                }
                ops.waitForConfirmsOrDie(5000);
                return null;
            });
        } catch (AmqpException e) {
            // RabbitMQ down or didn't confirm: leave the rows unsent, try again next round
            log.warn("Outbox: {} messages not confirmed, will retry: {}", batch.size(), e.getMessage());
            return;
        }

        outboxRepository.markSent(batch.stream().map(OutboxMessage::getId).toList(), Instant.now());
        log.info("Outbox: sent {} messages", batch.size());
    }
}
