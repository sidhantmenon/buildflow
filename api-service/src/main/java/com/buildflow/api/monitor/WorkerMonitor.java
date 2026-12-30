package com.buildflow.api.monitor;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.buildflow.api.cache.JobStatusCache;
import com.buildflow.api.model.Job;
import com.buildflow.api.model.JobStatus;
import com.buildflow.api.repository.JobRepository;

@Component
public class WorkerMonitor {

    private static final Logger log = LoggerFactory.getLogger(WorkerMonitor.class);

    private final JobRepository jobRepository;
    private final StringRedisTemplate redis;
    private final JobRecoveryService jobRecoveryService;
    private final JobStatusCache jobStatusCache;
    private final long stuckAfterSeconds;

    public WorkerMonitor(JobRepository jobRepository,
                         StringRedisTemplate redis,
                         JobRecoveryService jobRecoveryService,
                         JobStatusCache jobStatusCache,
                         @Value("${monitor.stuck-after-seconds:660}") long stuckAfterSeconds) {
        this.jobRepository = jobRepository;
        this.redis = redis;
        this.jobRecoveryService = jobRecoveryService;
        this.jobStatusCache = jobStatusCache;
        this.stuckAfterSeconds = stuckAfterSeconds;
    }

    @Scheduled(fixedRateString = "${monitor.check-interval-ms:30000}",
               initialDelayString = "${monitor.check-interval-ms:30000}")
    public void recoverJobsFromDeadWorkers() {
        List<Job> running = jobRepository.findByStatus(JobStatus.RUNNING);
        if (running.isEmpty()) {
            return;
        }

        Instant stuckBefore = Instant.now().minusSeconds(stuckAfterSeconds);
        Map<String, Boolean> aliveCache = new HashMap<>();   // check each worker only once per round

        for (Job job : running) {
            String workerId = job.getWorkerId();
            boolean alive;

            if (workerId == null) {
                alive = false;   // old job from before Day 10: no owner recorded
            } else {
                try {
                    alive = aliveCache.computeIfAbsent(workerId,
                            id -> Boolean.TRUE.equals(redis.hasKey("worker:" + id + ":heartbeat")));
                } catch (DataAccessException e) {
                    // Redis down: we can't tell dead from unknown, so do nothing this round
                    log.warn("Redis unavailable, skipping dead-worker check: {}", e.getMessage());
                    return;
                }
            }

            // A live worker can still leave a job stuck (e.g. finish() failed).
            // Workers kill commands after their timeout, so RUNNING far beyond it means stuck.
            boolean stuck = alive
                    && job.getStartedAt() != null
                    && job.getStartedAt().isBefore(stuckBefore);

            if (alive && !stuck) {
                continue;   // healthy
            }

            String why = alive ? "stuck for over " + stuckAfterSeconds + "s" : "worker " + workerId + " is dead";
            switch (jobRecoveryService.recover(job.getId())) {
                case REQUEUED -> {
                    jobStatusCache.evict(job.getId());
                    log.warn("Job {}: {}, re-queued", job.getId(), why);
                }
                case GAVE_UP -> {
                    jobStatusCache.evict(job.getId());
                    log.error("Job {}: {}, recovered too many times, marked FAILED", job.getId(), why);
                }
                case NOTHING -> { }   // finished or changed in the meantime
            }
        }
    }
}
