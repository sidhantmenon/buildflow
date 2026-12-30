package com.buildflow.api.monitor;

import java.time.Instant;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buildflow.api.config.RabbitConfig;
import com.buildflow.api.model.JobStatus;
import com.buildflow.api.model.OutboxMessage;
import com.buildflow.api.repository.JobRepository;
import com.buildflow.api.repository.OutboxRepository;

@Service
public class JobRecoveryService {

    public enum Outcome { REQUEUED, GAVE_UP, NOTHING }

    private final JobRepository jobRepository;
    private final OutboxRepository outboxRepository;
    private final int maxRecoveries;

    public JobRecoveryService(JobRepository jobRepository,
                              OutboxRepository outboxRepository,
                              @Value("${monitor.max-recoveries:3}") int maxRecoveries) {
        this.jobRepository = jobRepository;
        this.outboxRepository = outboxRepository;
        this.maxRecoveries = maxRecoveries;
    }

    /**
     * Rescue a job whose worker is dead or stuck. One transaction:
     * - rescued too many times already -> FAILED
     * - otherwise -> PENDING + an outbox row, so a message is guaranteed to be sent
     * NOTHING means it finished or changed in the meantime.
     */
    @Transactional
    public Outcome recover(Long jobId) {
        Instant now = Instant.now();

        String reason = "[buildflow] Gave up: the job had to be recovered " + maxRecoveries
                + " times (dead or stuck worker) and still did not finish";
        if (jobRepository.giveUp(jobId, JobStatus.RUNNING, JobStatus.FAILED, maxRecoveries, reason, now) == 1) {
            return Outcome.GAVE_UP;
        }

        if (jobRepository.requeue(jobId, JobStatus.RUNNING, JobStatus.PENDING, now) == 1) {
            outboxRepository.save(new OutboxMessage(jobId, RabbitConfig.ROUTING_KEY));
            return Outcome.REQUEUED;
        }
        return Outcome.NOTHING;
    }
}
