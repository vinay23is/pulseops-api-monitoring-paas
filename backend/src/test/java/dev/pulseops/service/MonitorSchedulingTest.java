package dev.pulseops.service;

import dev.pulseops.entity.Monitor;
import dev.pulseops.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class MonitorSchedulingTest extends IntegrationTest {

    @Autowired MonitorService monitorService;

    final Instant now = Instant.parse("2030-01-01T00:00:00Z");
    Monitor monitor;

    @BeforeEach
    void setUp() {
        monitor = monitorRepository.save(Monitor.builder().name("Monitor").url("https://example.com")
                .intervalSeconds(300).project(newProject(newUser())).build());
    }

    @Test
    void waitsForTheConfiguredInterval() {
        assertThat(monitorService.claimDueMonitors(now)).contains(monitor.getId());
        assertThat(monitorService.claimDueMonitors(now.plusSeconds(299))).doesNotContain(monitor.getId());
        assertThat(monitorService.claimDueMonitors(now.plusSeconds(300))).contains(monitor.getId());
    }

    @Test
    void releasedClaimIsDueAgain() {
        monitorService.claimDueMonitors(now);
        monitorService.releaseClaim(monitor.getId());
        assertThat(monitorService.claimDueMonitors(now)).contains(monitor.getId());
    }

    @Test
    void skipsInactiveMonitors() {
        monitorService.toggleActive(monitor.getId(), monitor.getProject().getId());
        assertThat(monitorService.claimDueMonitors(now)).doesNotContain(monitor.getId());
    }

    @Test
    void concurrentSchedulersDispatchOnce() throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            Callable<List<Long>> claim = () -> monitorService.claimDueMonitors(now);
            int claims = 0;
            for (Future<List<Long>> future : pool.invokeAll(Collections.nCopies(4, claim))) {
                claims += Collections.frequency(future.get(), monitor.getId());
            }
            assertThat(claims).isEqualTo(1);
        }
    }
}
