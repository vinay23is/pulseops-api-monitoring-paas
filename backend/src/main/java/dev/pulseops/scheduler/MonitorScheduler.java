package dev.pulseops.scheduler;

import dev.pulseops.service.MonitorService;
import dev.pulseops.service.MonitoringMetricsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "pulseops.monitor.scheduler-enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class MonitorScheduler {

    private final MonitorService monitorService;
    private final RedisTemplate<String, String> redisTemplate;
    private final MonitoringMetricsService metricsService;

    @Value("${pulseops.monitor.stream-name:monitor-checks}")
    private String streamName;

    @Scheduled(fixedDelayString = "${pulseops.monitor.dispatch-delay-ms:5000}")
    public void dispatch() {
        List<Long> monitorIds = monitorService.claimDueMonitors(Instant.now());
        metricsService.recordDispatchSize(monitorIds.size());
        log.debug("Scheduling {} monitors for health check", monitorIds.size());

        for (Long monitorId : monitorIds) {
            try {
                redisTemplate.opsForStream().add(streamName, Map.of("monitorId", String.valueOf(monitorId)));
            } catch (Exception e) {
                metricsService.recordEnqueueFailure();
                monitorService.releaseClaim(monitorId);
                log.error("Failed to enqueue monitor {}: {}", monitorId, e.getMessage());
            }
        }
    }
}
