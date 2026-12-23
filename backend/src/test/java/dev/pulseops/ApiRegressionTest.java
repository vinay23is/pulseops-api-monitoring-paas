package dev.pulseops;

import dev.pulseops.entity.Alert;
import dev.pulseops.entity.ApiKey;
import dev.pulseops.entity.CustomEvent;
import dev.pulseops.entity.Monitor;
import dev.pulseops.entity.Project;
import dev.pulseops.entity.User;
import dev.pulseops.entity.enums.AlertType;
import dev.pulseops.repository.AlertRepository;
import dev.pulseops.repository.ApiKeyRepository;
import dev.pulseops.repository.CustomEventRepository;
import dev.pulseops.service.AlertService;
import dev.pulseops.service.ApiKeyService;
import dev.pulseops.service.IncidentService;
import dev.pulseops.service.MonitorService;
import dev.pulseops.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ApiRegressionTest extends IntegrationTest {

    @Autowired AlertService alertService;
    @Autowired AlertRepository alertRepository;
    @Autowired ApiKeyService apiKeyService;
    @Autowired ApiKeyRepository apiKeyRepository;
    @Autowired CustomEventRepository customEventRepository;
    @Autowired IncidentService incidentService;
    @Autowired MonitorService monitorService;

    User owner;
    Project project;
    Monitor monitor;

    @BeforeEach
    void setUp() {
        owner = newUser();
        project = newProject(owner);
        monitor = newMonitor(project, "https://example.com");
        incidentService.openOrUpdate(monitor, "down");
        alertRepository.save(Alert.builder().monitor(monitor).type(AlertType.IN_APP).message("down").build());
    }

    @Test
    void listsProjectsWithMonitorCount() throws Exception {
        mvc.perform(get("/api/v1/projects").with(user(owner.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].monitorCount").value(1));
    }

    @Test
    void getsSingleProject() throws Exception {
        mvc.perform(get("/api/v1/projects/{id}", project.getId()).with(user(owner.getEmail())))
                .andExpect(status().isOk());
    }

    @Test
    void listsMonitors() throws Exception {
        mvc.perform(get("/api/v1/projects/{id}/monitors", project.getId()).with(user(owner.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].projectName").value("Project"));
    }

    @Test
    void loadsDashboard() throws Exception {
        mvc.perform(get("/api/v1/dashboard").with(user(owner.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openIncidents").value(1));
    }

    @Test
    void listsIncidentsAndAlerts() throws Exception {
        mvc.perform(get("/api/v1/incidents").with(user(owner.getEmail()))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/alerts").with(user(owner.getEmail()))).andExpect(status().isOk());
    }

    @Test
    void servesPublicStatusPage() throws Exception {
        mvc.perform(get("/api/v1/status/{slug}", project.getSlug()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"));
    }

    @Test
    void deletesMonitorThatHasAlerts() throws Exception {
        mvc.perform(delete("/api/v1/projects/{p}/monitors/{m}", project.getId(), monitor.getId())
                .with(user(owner.getEmail()))).andExpect(status().isNoContent());
        assertThat(monitorRepository.existsById(monitor.getId())).isFalse();
    }

    @Test
    void deletesProjectThatHasAlertsAndEvents() throws Exception {
        apiKeyService.create("key", project);
        ApiKey key = apiKeyRepository.findByProjectId(project.getId()).get(0);
        customEventRepository.save(CustomEvent.builder()
                .eventType("deploy").payload("{}").apiKey(key).project(project).build());

        mvc.perform(delete("/api/v1/projects/{p}", project.getId()).with(user(owner.getEmail())))
                .andExpect(status().isNoContent());
        assertThat(projectRepository.existsById(project.getId())).isFalse();
    }

    @Test
    void cannotRevokeAnotherProjectsApiKey() throws Exception {
        apiKeyService.create("key", project);
        ApiKey key = apiKeyRepository.findByProjectId(project.getId()).get(0);
        User attacker = newUser();
        Project attackerProject = newProject(attacker);

        mvc.perform(delete("/api/v1/projects/{p}/api-keys/{k}", attackerProject.getId(), key.getId())
                .with(user(attacker.getEmail()))).andExpect(status().isNotFound());
        assertThat(apiKeyRepository.findById(key.getId()).orElseThrow().getActive()).isTrue();

        mvc.perform(delete("/api/v1/projects/{p}/api-keys/{k}", project.getId(), key.getId())
                .with(user(owner.getEmail()))).andExpect(status().isNoContent());
        assertThat(apiKeyRepository.findById(key.getId()).orElseThrow().getActive()).isFalse();
    }

    @Test
    void savesAlertsForMonitorLoadedByWorker() {
        Monitor loaded = monitorService.getEntityById(monitor.getId());
        alertService.fireAlerts(loaded, "Monitor is DOWN");
        assertThat(alertRepository.findByMonitorIdOrderByCreatedAtDesc(monitor.getId()))
                .extracting(Alert::getType).contains(AlertType.MOCK_EMAIL);
    }

    @Test
    void setsAndClearsWebhookButRejectsPrivateUrls() throws Exception {
        updateWebhook("https://hooks.example.com/x").andExpect(status().isOk())
                .andExpect(jsonPath("$.webhookUrl").value("https://hooks.example.com/x"));
        updateWebhook("http://169.254.169.254/").andExpect(status().isBadRequest());
        updateWebhook("").andExpect(status().isOk()).andExpect(jsonPath("$.webhookUrl").isEmpty());
    }

    @Test
    void rejectsMonitorForPrivateAddress() throws Exception {
        mvc.perform(post("/api/v1/projects/{p}/monitors", project.getId()).with(user(owner.getEmail()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"internal\",\"url\":\"http://127.0.0.1:6379\"}"))
                .andExpect(status().isBadRequest());
    }

    private ResultActions updateWebhook(String url) throws Exception {
        return mvc.perform(put("/api/v1/projects/{p}/webhook", project.getId()).with(user(owner.getEmail()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"webhookUrl\":\"" + url + "\"}"));
    }
}
