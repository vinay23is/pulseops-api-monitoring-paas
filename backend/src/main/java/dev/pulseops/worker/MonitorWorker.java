package dev.pulseops.worker;

import dev.pulseops.entity.Monitor;
import dev.pulseops.exception.ResourceNotFoundException;
import dev.pulseops.service.AlertService;
import dev.pulseops.service.CheckResultService;
import dev.pulseops.service.IncidentService;
import dev.pulseops.service.MonitorService;
import dev.pulseops.service.MonitoringMetricsService;
import dev.pulseops.service.OutboundHttpClient;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs checks from the Redis stream. A message is acknowledged only after its result is stored,
 * so a check interrupted by a crash stays pending and is picked up by {@link #reclaimStale()}.
 */
@Component
@ConditionalOnProperty(name = "pulseops.monitor.worker-enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class MonitorWorker {

    /** Longer than the slowest check (60s timeout plus the webhook), so live work is never stolen. */
    private static final Duration STALE_AFTER = Duration.ofMinutes(2);
    private static final int MAX_DELIVERIES = 5;

    private final RedisTemplate<String, String> redisTemplate;
    private final MonitorService monitorService;
    private final CheckResultService checkResultService;
    private final IncidentService incidentService;
    private final AlertService alertService;
    private final OutboundHttpClient httpClient;
    private final MonitoringMetricsService metricsService;

    @Value("${pulseops.monitor.stream-name:monitor-checks}")
    private String streamName;

    @Value("${pulseops.monitor.consumer-group:workers}")
    private String groupName;

    @Value("${pulseops.monitor.consumer-name:worker-1}")
    private String consumerName;

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicBoolean running = new AtomicBoolean(false);

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        running.set(true);
        ensureStreamAndGroup();
        executor.submit(this::runLoop);
    }

    @PreDestroy
    public void stop() {
        running.set(false);
        executor.shutdownNow();
    }

    private void ensureStreamAndGroup() {
        try {
            redisTemplate.opsForStream().createGroup(streamName, ReadOffset.from("0"), groupName);
        } catch (Exception e) {
            log.debug("Stream group not created (it usually exists already): {}", e.getMessage());
        }
    }

    private void runLoop() {
        log.info("MonitorWorker {} started, consuming from stream: {}", consumerName, streamName);
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            try {
                List<MapRecord<String, Object, Object>> messages = redisTemplate.opsForStream().read(
                        Consumer.from(groupName, consumerName),
                        StreamReadOptions.empty().count(10).block(Duration.ofSeconds(1)),
                        StreamOffset.create(streamName, ReadOffset.lastConsumed())
                );
                submit(messages);
            } catch (Exception e) {
                if (!running.get()) break;
                log.warn("Worker loop error: {}", e.getMessage());
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                ensureStreamAndGroup(); // Redis may have restarted without its data
            }
        }
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void reclaimStale() {
        try {
            reclaimStale(STALE_AFTER);
        } catch (Exception e) {
            log.warn("Could not reclaim stale checks: {}", e.getMessage());
        }
    }

    void reclaimStale(Duration minIdle) {
        for (PendingMessage pending : redisTemplate.opsForStream()
                .pending(streamName, groupName, Range.unbounded(), 100)) {
            if (pending.getElapsedTimeSinceLastDelivery().compareTo(minIdle) < 0) continue;
            if (pending.getTotalDeliveryCount() >= MAX_DELIVERIES) {
                log.error("Dropping check {} after {} attempts", pending.getId(), pending.getTotalDeliveryCount());
                complete(pending.getId());
            } else {
                submit(redisTemplate.opsForStream()
                        .claim(streamName, groupName, consumerName, minIdle, pending.getId()));
            }
        }
    }

    private void submit(List<MapRecord<String, Object, Object>> messages) {
        if (messages == null) return;
        messages.forEach(message -> executor.submit(() -> handle(message)));
    }

    private void handle(MapRecord<String, Object, Object> message) {
        try {
            if (processMonitor(Long.parseLong(String.valueOf(message.getValue().get("monitorId"))))) {
                complete(message.getId());
            }
        } catch (ResourceNotFoundException | NumberFormatException e) {
            log.warn("Discarding check {}: {}", message.getId(), e.getMessage());
            complete(message.getId());
        } catch (Exception e) {
            log.error("Check {} failed and will be retried: {}", message.getId(), e.getMessage());
        }
    }

    /** Acknowledges and deletes the entry, so the stream does not grow forever. */
    private void complete(RecordId id) {
        redisTemplate.opsForStream().acknowledge(streamName, groupName, id);
        redisTemplate.opsForStream().delete(streamName, id);
    }

    /** Returns false if shutdown interrupted the check, so its result means nothing. */
    private boolean processMonitor(Long monitorId) {
        Monitor monitor = monitorService.getEntityById(monitorId);
        if (!monitor.getActive()) return true;

        long start = System.currentTimeMillis();
        Integer statusCode = null;
        String errorMessage = null;
        try {
            statusCode = httpClient.send(HttpMethod.valueOf(monitor.getMethod().name()), monitor.getUrl(),
                    Duration.ofSeconds(monitor.getTimeoutSeconds()));
            if (!statusCode.equals(monitor.getExpectedStatusCode())) {
                errorMessage = "Expected " + monitor.getExpectedStatusCode() + " but got " + statusCode;
            }
        } catch (Exception e) {
            errorMessage = OutboundHttpClient.describe(e);
        }
        if (!running.get()) return false;

        boolean success = errorMessage == null;
        long latencyMs = System.currentTimeMillis() - start;
        metricsService.recordCheck(success, latencyMs);
        checkResultService.save(monitor, statusCode, latencyMs, success, errorMessage);
        monitorService.updateLastCheckedAt(monitorId);

        boolean wasDown = incidentService.hasOpenIncident(monitorId);
        if (!success) {
            incidentService.openOrUpdate(monitor, errorMessage);
            if (!wasDown) {
                alertService.fireAlerts(monitor, "Monitor " + monitor.getName() + " is DOWN: " + errorMessage);
            }
        } else if (wasDown) {
            incidentService.resolveIfOpen(monitor);
            alertService.fireAlerts(monitor, "Monitor " + monitor.getName() + " has RECOVERED");
        }
        log.debug("Checked {} → success={} latency={}ms status={}", monitor.getUrl(), success, latencyMs, statusCode);
        return true;
    }
}
