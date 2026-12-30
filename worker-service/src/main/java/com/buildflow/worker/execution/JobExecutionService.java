package com.buildflow.worker.execution;

import java.io.IOException;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.buildflow.worker.cache.JobStatusCache;
import com.buildflow.worker.heartbeat.WorkerIdentity;
import com.buildflow.worker.messaging.JobMessagePublisher;
import com.buildflow.worker.model.Job;
import com.buildflow.worker.model.JobStatus;
import com.buildflow.worker.repository.JobRepository;

@Service
public class JobExecutionService {

    private static final Logger log = LoggerFactory.getLogger(JobExecutionService.class);

    private final JobRepository jobRepository;
    private final CommandRunner commandRunner;
    private final JobStatusCache jobStatusCache;
    private final JobMessagePublisher jobMessagePublisher;
    private final WorkerIdentity workerIdentity;
    private final int maxRetries;

    public JobExecutionService(JobRepository jobRepository,
                               CommandRunner commandRunner,
                               JobStatusCache jobStatusCache,
                               JobMessagePublisher jobMessagePublisher,
                               WorkerIdentity workerIdentity,
                               @Value("${worker.max-retries:3}") int maxRetries){
        this.jobRepository = jobRepository;
        this.commandRunner = commandRunner;
        this.jobStatusCache = jobStatusCache;
        this.jobMessagePublisher = jobMessagePublisher;
        this.workerIdentity = workerIdentity;
        this.maxRetries = maxRetries;
    }

    public void execute(Long jobId) {
        String me = workerIdentity.getId();
        Job job = jobRepository.findById(jobId).orElse(null);
        if (job == null) {
            log.warn("Job {} not found, ignoring message", jobId);
            return;
        }

        // 1. Claim: PENDING -> RUNNING
                int claimed = jobRepository.claim(jobId, JobStatus.PENDING, JobStatus.RUNNING,
                me, Instant.now());
        if (claimed == 0) {
            log.info("Job {} is {} (not PENDING), skipping", jobId, job.getStatus());
            return;
        }
        log.info("Job {} RUNNING (attempt {}): {}", jobId, job.getRetryCount() + 1, job.getCommand());
        jobStatusCache.putStatus(jobId, JobStatus.RUNNING);

        // 2. Run the command
        boolean succeeded;
        String output;
        Integer exitCode;
        try {
            CommandRunner.Result result = commandRunner.run(job.getCommand());
            succeeded = (result.exitCode() == 0);
            output = result.output();
            exitCode = result.exitCode();
        } catch (IOException e) {
            succeeded = false;
            output = "[buildflow] Could not start command: " + e.getMessage();
            exitCode = null;
        } catch (InterruptedException e) {
            // Worker is shutting down: not the job's fault. Give it back without using a retry.
            if (jobRepository.release(jobId, JobStatus.RUNNING, JobStatus.PENDING, Instant.now(), me) == 1) {
                jobStatusCache.putStatus(jobId, JobStatus.PENDING);
                log.warn("Worker shutting down, released job {} back to the queue", jobId);
            } else {
                log.warn("Worker shutting down, job {} was no longer ours, left it alone", jobId);
            }
            Thread.currentThread().interrupt();
            //Throwing makes Spring tell RabbitMQ "not done": the message goes back to job.queue
            throw new IllegalStateException("Worker shutting down, job "+jobId+" released");
        }

        // 3. Decide what happens next. Every write check we still own the job(fencing).
                // 3. Decide what happens next. Every write checks we still own the job (fencing).
        if (succeeded) {
            if (jobRepository.finish(jobId, JobStatus.SUCCESS, output, exitCode, Instant.now(),
                    me, JobStatus.RUNNING) == 0) {
                dropStaleResult(jobId);
                return;
            }
            jobStatusCache.putStatus(jobId, JobStatus.SUCCESS);
            log.info("Job {} SUCCESS", jobId);

        } else if (job.getRetryCount() < maxRetries) {
            if (jobRepository.scheduleRetry(jobId, JobStatus.PENDING, output, exitCode, Instant.now(),
                    me, JobStatus.RUNNING) == 0) {
                dropStaleResult(jobId);
                return;
            }
            jobStatusCache.putStatus(jobId, JobStatus.PENDING);
            jobMessagePublisher.sendToRetry(jobId);
            log.warn("Job {} failed (exit code {}), retry {}/{} scheduled",
                    jobId, exitCode, job.getRetryCount() + 1, maxRetries);

        } else {
            if (jobRepository.finish(jobId, JobStatus.FAILED, output, exitCode, Instant.now(),
                    me, JobStatus.RUNNING) == 0) {
                dropStaleResult(jobId);
                return;
            }
            jobStatusCache.putStatus(jobId, JobStatus.FAILED);
            jobMessagePublisher.sendToDeadLetter(jobId);
            log.error("Job {} FAILED after {} retries, sent to dead-letter queue", jobId, maxRetries);
        }
    }

    // The job was re-queued while we ran it and now belongs to another worker.
    // Our result is out of date: don't save it, don't touch Redis, don't send messages.
    private void dropStaleResult(Long jobId) {
        log.warn("Job {} is no longer owned by this worker (it was re-queued), dropping this result", jobId);
    }
}
