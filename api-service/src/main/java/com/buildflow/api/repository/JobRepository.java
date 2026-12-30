package com.buildflow.api.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.buildflow.api.model.Job;
import com.buildflow.api.model.JobStatus;

public interface JobRepository extends JpaRepository<Job, Long> {

    List<Job> findByStatus(JobStatus status);

    List<Job> findByOwnerUsernameOrderByCreatedAtDesc(String username);

    Optional<Job> findByIdAndOwnerUsername(Long id, String username);

    @Override
    @EntityGraph(attributePaths = "owner")
    List<Job> findAll();

    /** Dead or stuck worker's job: RUNNING -> PENDING, only if still RUNNING. Counts the recovery. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE Job j
               SET j.status = :pending, j.workerId = null, j.updatedAt = :now,
                   j.recoveryCount = j.recoveryCount + 1
             WHERE j.id = :id AND j.status = :running
            """)
    int requeue(@Param("id") Long id,
                @Param("running") JobStatus running,
                @Param("pending") JobStatus pending,
                @Param("now") Instant now);

    /** Rescued too many times: RUNNING -> FAILED instead. Returns 1 if it gave up on the job. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE Job j
               SET j.status = :failed, j.workerId = null, j.updatedAt = :now, j.output = :reason
             WHERE j.id = :id AND j.status = :running AND j.recoveryCount >= :maxRecoveries
            """)
    int giveUp(@Param("id") Long id,
               @Param("running") JobStatus running,
               @Param("failed") JobStatus failed,
               @Param("maxRecoveries") int maxRecoveries,
               @Param("reason") String reason,
               @Param("now") Instant now);
        }
