package dev.pulseops.service;

import java.time.Duration;
import java.util.Map;
import dev.pulseops.dto.alert.AlertResponse;
import dev.pulseops.entity.Alert;
import dev.pulseops.entity.Monitor;
import dev.pulseops.entity.enums.AlertStatus;
import dev.pulseops.entity.enums.AlertType;
import dev.pulseops.repository.AlertRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class AlertService {

    private static final Duration WEBHOOK_TIMEOUT = Duration.ofSeconds(5);

    private final AlertRepository alertRepository;
    private final OutboundHttpClient httpClient;

    /**
     * Not transactional on purpose: each alert commits on its own, and no database connection
     * is held while the webhook call is in flight.
     */
    public void fireAlerts(Monitor monitor, String message) {
        createInAppAlert(monitor, message);
        createMockEmailAlert(monitor, message);
        fireWebhookIfConfigured(monitor, message);
    }

    private void createInAppAlert(Monitor monitor, String message) {
        Alert alert = Alert.builder()
                .monitor(monitor)
                .type(AlertType.IN_APP)
                .message(message)
                .status(AlertStatus.SENT)
                .sentAt(Instant.now())
                .build();
        alertRepository.save(alert);
    }

    private void createMockEmailAlert(Monitor monitor, String message) {
        Alert alert = Alert.builder()
                .monitor(monitor)
                .type(AlertType.MOCK_EMAIL)
                .message("[MOCK EMAIL] To: " + monitor.getProject().getUser().getEmail() + " | " + message)
                .status(AlertStatus.SENT)
                .sentAt(Instant.now())
                .build();
        alertRepository.save(alert);
        log.info("[MOCK EMAIL] Alert for monitor {} — {}", monitor.getName(), message);
    }

    private void fireWebhookIfConfigured(Monitor monitor, String message) {
        String webhookUrl = monitor.getProject().getWebhookUrl();
        if (webhookUrl == null || webhookUrl.isBlank()) return;

        Alert alert = Alert.builder()
                .monitor(monitor)
                .type(AlertType.WEBHOOK)
                .message(message)
                .webhookUrl(webhookUrl)
                .build();
        try {
            int status = httpClient.postJson(webhookUrl, Map.of(
                    "text", message, // the field Slack-compatible receivers display
                    "monitor", monitor.getName(),
                    "message", message,
                    "timestamp", Instant.now().toString()), WEBHOOK_TIMEOUT);
            if (status / 100 != 2) throw new IllegalStateException("Webhook returned HTTP " + status);
            alert.setStatus(AlertStatus.SENT);
            alert.setSentAt(Instant.now());
        } catch (Exception e) {
            alert.setStatus(AlertStatus.FAILED);
            alert.setFailureReason(OutboundHttpClient.describe(e));
            log.warn("Webhook delivery failed for monitor {}: {}", monitor.getName(), e.getMessage());
        }
        alertRepository.save(alert);
    }

    @Transactional(readOnly = true)
    public List<AlertResponse> getByUser(Long userId, int limit) {
        return alertRepository.findByUserIdOrderByCreatedAtDesc(userId, PageRequest.of(0, limit)).stream()
                .map(AlertResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AlertResponse> getByProject(Long projectId, int limit) {
        return alertRepository.findByProjectIdOrderByCreatedAtDesc(projectId, PageRequest.of(0, limit)).stream()
                .map(AlertResponse::from)
                .toList();
    }
}
