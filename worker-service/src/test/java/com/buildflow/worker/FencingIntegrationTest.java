package com.buildflow.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import com.buildflow.worker.model.JobStatus;
import com.buildflow.worker.repository.JobRepository;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=create",
    "worker.retry-delay-ms=1000"
})
@Import(TestcontainersConfig.class)
class FencingIntegrationTest {

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JobRepository jobRepository;

    @Test
    void oldWorker_cannotOverwriteResult_ofJobNowOwnedByAnotherWorker() {
        //A job that was re-queued and is now being run by "new-worker"
        jdbcTemplate.update("""
            INSERT INTO jobs (id, command, status, retry_count, worker_id)
            VALUES (3001, 'echo hi', 'RUNNING', 0, 'new-worker')""");
        
            //The old worker finishes late and tries to save its result
            int changed = jobRepository.finish(3001L, JobStatus.SUCCESS, "stale output", 0, 
                Instant.now(), "old-worker", JobStatus.RUNNING);

            assertThat(changed).isEqualTo(0);
            Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT status, output, worker_id FROM jobs WHERE id = 3001");
            assertThat(row.get("status")).isEqualTo("RUNNING");
            assertThat(row.get("output")).isNull();
            assertThat(row.get("worker_id")).isEqualTo("new-worker");

            // The real owner cna still finish it
            assertThat(jobRepository.finish(3001L, JobStatus.SUCCESS, "real output", 0,
            Instant.now(), "new-worker", JobStatus.RUNNING)).isEqualTo(1);
    }

    @Test
    void oldWorker_shuttingDown_cannotReleaseJobOwnedByAnotherWorker() {
        jdbcTemplate.update("""
            INSERT INTO JOBS(id, command, status, retry_count, worker_id)
            VALUES (3002, 'echo hi', 'RUNNING', 0, 'new-worker')""");

        int changed = jobRepository.release(3002L, JobStatus.RUNNING, JobStatus.PENDING,
            Instant.now(), "old-worker");

        assertThat(changed).isEqualTo(0);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM jobs WHERE id = 3002", 
        String.class)).isEqualTo("RUNNING");
    }
}
