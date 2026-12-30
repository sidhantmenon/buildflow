package com.buildflow.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import com.buildflow.api.model.Role;
import com.buildflow.api.model.User;
import com.buildflow.api.monitor.WorkerMonitor;
import com.buildflow.api.repository.UserRepository;

@SpringBootTest                                   // no properties -> same context as the other API tests
@Import(TestcontainersConfig.class)
class JobRecoveryIntegrationTest {

    @Autowired private WorkerMonitor monitor;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository userRepository;
    @Autowired private StringRedisTemplate redis;

    private Long ownerId;

    @BeforeEach
    void setUp() {
        ownerId = userRepository.save(new User("rec-" + System.nanoTime(), "not-a-real-hash", Role.USER)).getId();
    }

    /** A job that a worker claimed at startedAt and is still RUNNING. */
    private void runningJob(long id, String workerId, int recoveryCount, Instant startedAt) {
        jdbc.update("""
                INSERT INTO jobs (id, owner_id, repo_url, branch, command, status, retry_count,
                                  recovery_count, worker_id, created_at, updated_at, started_at)
                VALUES (?, ?, 'https://github.com/x/y', 'main', 'echo hi', 'RUNNING', 0, ?, ?, now(), now(), ?)
                """, id, ownerId, recoveryCount, workerId, Timestamp.from(startedAt));
    }

    private Map<String, Object> row(long id) {
        return jdbc.queryForMap("SELECT status, recovery_count, worker_id FROM jobs WHERE id = ?", id);
    }

    private int outboxRows(long id) {
        return jdbc.queryForObject("SELECT count(*) FROM outbox WHERE job_id = ?", Integer.class, id);
    }

    @Test
    void deadWorker_jobIsRequeued_andMessageQueued() {
        runningJob(9001, "dead-worker-1", 0, Instant.now());      // no heartbeat key = dead

        monitor.recoverJobsFromDeadWorkers();

        assertThat(row(9001).get("status")).isEqualTo("PENDING");
        assertThat(row(9001).get("recovery_count")).isEqualTo(1);
        assertThat(row(9001).get("worker_id")).isNull();
        assertThat(outboxRows(9001)).isEqualTo(1);
    }

    @Test
    void liveWorker_stuckJob_isRequeued_butHealthyJobIsLeftAlone() {
        redis.opsForValue().set("worker:alive-worker-1:heartbeat", "now", Duration.ofMinutes(1));
        runningJob(9002, "alive-worker-1", 0, Instant.now().minus(Duration.ofHours(2)));   // way past the timeout
        runningJob(9003, "alive-worker-1", 0, Instant.now());                              // just started

        monitor.recoverJobsFromDeadWorkers();

        assertThat(row(9002).get("status")).isEqualTo("PENDING");
        assertThat(row(9003).get("status")).isEqualTo("RUNNING");
        assertThat(outboxRows(9003)).isEqualTo(0);
    }

    @Test
    void jobRecoveredTooManyTimes_isMarkedFailed_andNotRequeued() {
        runningJob(9004, "dead-worker-2", 3, Instant.now());      // already rescued 3 times

        monitor.recoverJobsFromDeadWorkers();

        assertThat(row(9004).get("status")).isEqualTo("FAILED");
        assertThat(outboxRows(9004)).isEqualTo(0);
    }
}
