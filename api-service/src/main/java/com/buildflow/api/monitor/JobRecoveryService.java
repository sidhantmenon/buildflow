package com.buildflow.api.monitor;

import java.time.Instant;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buildflow.api.config.RabbitConfig;
import com.buildflow.api.model.JobStatus;
import com.buildflow.api.model.OutboxMessage;
import com.buildflow.api.repository.JobRepository;
import com.buildflow.api.repository.OutboxRepository;

@Service
public class JobRecoveryService {

    private final JobRepository jobRepository;
    private final OutboxRepository outboxRepository;

    public JobRecoveryService(JobRepository jobRepository, OutboxRepository outboxRepository) {
        this.jobRepository = jobRepository;
        this.outboxRepository = outboxRepository;
    }

    /** RUNNING -> PENDING and queue a message for it, in one transaction. True if this call reset it. */
    @Transactional
    public boolean requeue(Long jobId) {
        int reset = jobRepository.requeue(jobId, JobStatus.RUNNING, JobStatus.PENDING, Instant.now());
        if (reset == 1) {
            outboxRepository.save(new OutboxMessage(jobId, RabbitConfig.ROUTING_KEY));
            return true;
        }
        return false;
    }
}
