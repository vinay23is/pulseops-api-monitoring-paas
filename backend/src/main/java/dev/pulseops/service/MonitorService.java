package dev.pulseops.service;

import java.time.Instant;
import dev.pulseops.security.OutboundAddressPolicy;
import dev.pulseops.repository.AlertRepository;
import dev.pulseops.dto.monitor.CreateMonitorRequest;
import dev.pulseops.dto.monitor.MonitorResponse;
import dev.pulseops.entity.Monitor;
import dev.pulseops.entity.Project;
import dev.pulseops.entity.enums.MonitorMethod;
import dev.pulseops.exception.ResourceNotFoundException;
import dev.pulseops.repository.MonitorRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MonitorService {

    private final MonitorRepository monitorRepository;
    private final AlertRepository alertRepository;
    private final OutboundAddressPolicy addressPolicy;

    @Transactional
    public MonitorResponse create(CreateMonitorRequest request, Project project) {
        addressPolicy.validateUrl(request.url());
        Monitor monitor = Monitor.builder()
                .name(request.name())
                .url(request.url())
                .method(request.method() != null ? request.method() : MonitorMethod.GET)
                .expectedStatusCode(request.expectedStatusCode() != null ? request.expectedStatusCode() : 200)
                .intervalSeconds(request.intervalSeconds() != null ? request.intervalSeconds() : 60)
                .timeoutSeconds(request.timeoutSeconds() != null ? request.timeoutSeconds() : 10)
                .active(request.active() != null ? request.active() : true)
                .project(project)
                .build();
        return MonitorResponse.from(monitorRepository.save(monitor));
    }

    public List<MonitorResponse> listByProject(Long projectId) {
        return monitorRepository.findByProjectId(projectId).stream()
                .map(MonitorResponse::from)
                .toList();
    }

    public MonitorResponse getById(Long monitorId, Long projectId) {
        return monitorRepository.findByIdAndProjectId(monitorId, projectId)
                .map(MonitorResponse::from)
                .orElseThrow(() -> new ResourceNotFoundException("Monitor not found: " + monitorId));
    }

    public Monitor getEntityById(Long monitorId) {
        return monitorRepository.findWithProjectAndOwnerById(monitorId)
                .orElseThrow(() -> new ResourceNotFoundException("Monitor not found: " + monitorId));
    }

    @Transactional
    public MonitorResponse update(Long monitorId, Long projectId, CreateMonitorRequest request) {
        addressPolicy.validateUrl(request.url());
        Monitor monitor = monitorRepository.findByIdAndProjectId(monitorId, projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Monitor not found: " + monitorId));
        if (request.name() != null) monitor.setName(request.name());
        if (request.url() != null) monitor.setUrl(request.url());
        if (request.method() != null) monitor.setMethod(request.method());
        if (request.expectedStatusCode() != null) monitor.setExpectedStatusCode(request.expectedStatusCode());
        if (request.intervalSeconds() != null) monitor.setIntervalSeconds(request.intervalSeconds());
        if (request.timeoutSeconds() != null) monitor.setTimeoutSeconds(request.timeoutSeconds());
        if (request.active() != null) monitor.setActive(request.active());
        monitor.setNextCheckAt(null); // apply the new settings right away
        return MonitorResponse.from(monitorRepository.save(monitor));
    }

    @Transactional
    public void delete(Long monitorId, Long projectId) {
        Monitor monitor = monitorRepository.findByIdAndProjectId(monitorId, projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Monitor not found: " + monitorId));
        alertRepository.deleteByMonitorId(monitorId);
        monitorRepository.delete(monitor);
    }

    @Transactional
    public void updateLastCheckedAt(Long monitorId) {
        monitorRepository.updateLastCheckedAt(monitorId, Instant.now());
    }

    /**
     * Claims every monitor whose interval has elapsed and returns their ids. The claim is a
     * conditional update, so several backend instances can run the scheduler without
     * dispatching the same check twice.
     */
    @Transactional
    public List<Long> claimDueMonitors(Instant now) {
        return monitorRepository.findDueMonitors(now).stream()
                .filter(m -> {
                    // Never schedule the next check before this one could have timed out.
                    int delay = Math.max(m.getIntervalSeconds(), m.getTimeoutSeconds());
                    return monitorRepository.claimCheck(m.getId(), now, now.plusSeconds(delay)) == 1;
                })
                .map(Monitor::getId)
                .toList();
    }

    @Transactional
    public void releaseClaim(Long monitorId) {
        monitorRepository.makeDue(monitorId);
    }

    @Transactional
    public MonitorResponse toggleActive(Long monitorId, Long projectId) {
        Monitor monitor = monitorRepository.findByIdAndProjectId(monitorId, projectId)
                .orElseThrow(() -> new ResourceNotFoundException("Monitor not found: " + monitorId));
        monitor.setActive(!monitor.getActive());
        monitor.setNextCheckAt(null);
        return MonitorResponse.from(monitorRepository.save(monitor));
    }
}
