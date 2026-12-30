package com.buildflow.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.rabbitmq.RabbitMQContainer;

import com.buildflow.api.config.RabbitConfig;
import com.buildflow.api.dto.CreateJobRequest;
import com.buildflow.api.model.OutboxMessage;
import com.buildflow.api.model.Role;
import com.buildflow.api.model.User;
import com.buildflow.api.repository.OutboxRepository;
import com.buildflow.api.repository.UserRepository;
import com.buildflow.api.service.JobService;

@SpringBootTest
@Import(TestcontainersConfig.class)
class OutboxIntegrationTest {

    @Autowired private JobService jobService;
    @Autowired private UserRepository userRepository;
    @Autowired private OutboxRepository outboxRepository;
    @Autowired private RabbitTemplate rabbitTemplate;
    @Autowired private AmqpAdmin amqpAdmin;
    @Autowired private RabbitMQContainer rabbit;      // the Testcontainers RabbitMQ

    private String username;

    @BeforeEach
    void setUp() {
        amqpAdmin.purgeQueue(RabbitConfig.QUEUE, false);
        username = "outbox-" + System.nanoTime();
        userRepository.save(new User(username, "not-a-real-hash", Role.USER));
    }

    @Test
    void jobCreatedWhileRabbitIsDown_isSentOnceRabbitIsBack() throws Exception {
        var docker = DockerClientFactory.instance().client();

        // 1. Freeze RabbitMQ: it stops answering, like a broker that has hung
        docker.pauseContainerCmd(rabbit.getContainerId()).exec();
        Long jobId;
        try {
            // 2. Submitting still works: createJob no longer touches RabbitMQ
            jobId = jobService.createJob(
                    new CreateJobRequest("https://github.com/x/y", "main", "echo hi"), username).id();

            // 3. Give the relay a few rounds: nothing can be confirmed, so the row stays unsent
            Thread.sleep(3000);
            assertThat(outboxRepository.findTop100BySentAtIsNullOrderByIdAsc())
                    .extracting(OutboxMessage::getJobId)
                    .contains(jobId);
        } finally {
            // 4. Bring RabbitMQ back, even if an assertion failed
            docker.unpauseContainerCmd(rabbit.getContainerId()).exec();
        }

                // 5. The relay retries and our message arrives. Other tests' leftover messages may come first.
        assertThat(receiveUntil(jobId.toString(), 20_000)).isTrue();
    }

    /** Take messages off job.queue until we see the expected one or time runs out. */
    private boolean receiveUntil(String expected, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Object message = rabbitTemplate.receiveAndConvert(RabbitConfig.QUEUE, 1000);
            if (expected.equals(message)) {
                return true;
            }
        }
        return false;
    }
}
