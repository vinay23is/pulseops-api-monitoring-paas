package dev.pulseops.worker;

import com.sun.net.httpserver.HttpServer;
import dev.pulseops.entity.Alert;
import dev.pulseops.entity.CheckResult;
import dev.pulseops.entity.Monitor;
import dev.pulseops.entity.Project;
import dev.pulseops.entity.enums.AlertStatus;
import dev.pulseops.entity.enums.AlertType;
import dev.pulseops.repository.AlertRepository;
import dev.pulseops.repository.CheckResultRepository;
import dev.pulseops.service.ProjectService;
import dev.pulseops.support.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@TestPropertySource(properties = {
        "pulseops.monitor.worker-enabled=true",
        "pulseops.monitor.stream-name=worker-test",
        "pulseops.monitor.allow-private-targets=true"
})
@DirtiesContext
class MonitorWorkerTest extends IntegrationTest {

    @Autowired MonitorWorker worker;
    @Autowired ProjectService projectService;
    @Autowired StringRedisTemplate redis;
    @Autowired CheckResultRepository checkResultRepository;
    @Autowired AlertRepository alertRepository;

    final BlockingQueue<String> webhookBodies = new LinkedBlockingQueue<>();
    HttpServer server;
    String baseUrl;
    Project project;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/status/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            exchange.sendResponseHeaders(Integer.parseInt(path.substring(path.lastIndexOf('/') + 1)), -1);
            exchange.close();
        });
        server.createContext("/hook", exchange -> {
            webhookBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        project = newProject(newUser());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void non2xxStatusCountsAsUpWhenExpected() {
        Monitor monitor = monitorExpecting(404, baseUrl + "/status/404");
        enqueue(monitor);

        CheckResult result = awaitResult(monitor);
        assertThat(result.getSuccess()).isTrue();
        assertThat(result.getStatusCode()).isEqualTo(404);
    }

    @Test
    void recordsActualStatusAndSendsWebhookWhenDown() throws Exception {
        setWebhook(baseUrl + "/hook");
        Monitor monitor = monitorExpecting(200, baseUrl + "/status/503");
        enqueue(monitor);

        assertThat(awaitResult(monitor).getStatusCode()).isEqualTo(503);
        assertThat(webhookBodies.poll(5, TimeUnit.SECONDS)).contains("is DOWN: Expected 200 but got 503");
        await().untilAsserted(() -> assertThat(alertRepository.findByMonitorIdOrderByCreatedAtDesc(monitor.getId()))
                .filteredOn(a -> a.getType() == AlertType.WEBHOOK)
                .extracting(Alert::getStatus).containsExactly(AlertStatus.SENT));
    }

    @Test
    void failedWebhookIsRecorded() {
        setWebhook(baseUrl + "/status/500");
        Monitor monitor = monitorExpecting(200, baseUrl + "/status/503");
        enqueue(monitor);

        await().untilAsserted(() -> assertThat(alertRepository.findByMonitorIdOrderByCreatedAtDesc(monitor.getId()))
                .filteredOn(a -> a.getType() == AlertType.WEBHOOK)
                .singleElement()
                .satisfies(a -> {
                    assertThat(a.getStatus()).isEqualTo(AlertStatus.FAILED);
                    assertThat(a.getFailureReason()).contains("HTTP 500");
                }));
    }

    @Test
    void recoversCheckLeftBehindByCrashedWorker() {
        Monitor monitor = monitorExpecting(200, baseUrl + "/status/200");
        // One atomic script adds and reads the message, so the live worker cannot take it first.
        redis.execute(RedisScript.of("""
                redis.call('XADD', KEYS[1], '*', 'monitorId', ARGV[1])
                redis.call('XREADGROUP', 'GROUP', 'workers', 'crashed', 'STREAMS', KEYS[1], '>')
                """), List.of("worker-test"), monitor.getId().toString());
        assertThat(pendingFor("crashed")).isEqualTo(1);

        worker.reclaimStale(Duration.ZERO);

        assertThat(awaitResult(monitor).getSuccess()).isTrue();
        await().untilAsserted(() -> {
            assertThat(pendingFor("crashed")).isZero();
            assertThat(redis.opsForStream().size("worker-test")).isZero();
        });
    }

    private long pendingFor(String consumer) {
        return redis.opsForStream().pending("worker-test", Consumer.from("workers", consumer),
                Range.unbounded(), 10).size();
    }

    private Monitor monitorExpecting(int status, String url) {
        return monitorRepository.save(Monitor.builder()
                .name("Monitor").url(url).expectedStatusCode(status).project(project).build());
    }

    private void setWebhook(String url) {
        projectService.updateWebhook(project.getId(), project.getUser().getId(), url);
    }

    private void enqueue(Monitor monitor) {
        redis.opsForStream().add("worker-test", Map.of("monitorId", monitor.getId().toString()));
    }

    private CheckResult awaitResult(Monitor monitor) {
        return await().atMost(Duration.ofSeconds(10)).until(
                () -> checkResultRepository.findByMonitorIdOrderByCheckedAtDesc(monitor.getId(), PageRequest.of(0, 1)),
                (List<CheckResult> results) -> !results.isEmpty()).get(0);
    }
}
