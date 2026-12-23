package dev.pulseops.service;

import dev.pulseops.security.OutboundAddressPolicy;
import dev.pulseops.repository.CustomEventRepository;
import dev.pulseops.repository.AlertRepository;
import dev.pulseops.dto.project.CreateProjectRequest;
import dev.pulseops.dto.project.ProjectResponse;
import dev.pulseops.entity.Project;
import dev.pulseops.entity.User;
import dev.pulseops.exception.ResourceNotFoundException;
import dev.pulseops.exception.UnauthorizedException;
import dev.pulseops.repository.ProjectRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ProjectService {

    private final ProjectRepository projectRepository;
    private final AlertRepository alertRepository;
    private final CustomEventRepository customEventRepository;
    private final OutboundAddressPolicy addressPolicy;

    @Transactional
    public ProjectResponse create(CreateProjectRequest request, User user) {
        if (projectRepository.existsBySlug(request.slug())) {
            throw new IllegalArgumentException("Project slug already taken: " + request.slug());
        }
        Project project = Project.builder()
                .name(request.name())
                .slug(request.slug())
                .description(request.description())
                .webhookUrl(normalizeWebhook(request.webhookUrl()))
                .user(user)
                .build();
        return ProjectResponse.from(projectRepository.save(project));
    }

    public List<ProjectResponse> listByUser(Long userId) {
        return projectRepository.findByUserId(userId).stream()
                .map(ProjectResponse::from)
                .toList();
    }

    public ProjectResponse getById(Long projectId, Long userId) {
        return projectRepository.findByIdAndUserId(projectId, userId)
                .map(ProjectResponse::from)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found: " + projectId));
    }

    public Project getEntityById(Long projectId, Long userId) {
        return projectRepository.findByIdAndUserId(projectId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found: " + projectId));
    }

    @Transactional
    public void delete(Long projectId, Long userId) {
        Project project = projectRepository.findByIdAndUserId(projectId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found: " + projectId));
        alertRepository.deleteByProjectId(projectId);
        customEventRepository.deleteByProjectId(projectId);
        projectRepository.delete(project);
    }

    @Transactional
    public ProjectResponse updateWebhook(Long projectId, Long userId, String webhookUrl) {
        Project project = getEntityById(projectId, userId);
        project.setWebhookUrl(normalizeWebhook(webhookUrl));
        return ProjectResponse.from(projectRepository.save(project));
    }

    private String normalizeWebhook(String webhookUrl) {
        if (webhookUrl == null || webhookUrl.isBlank()) return null;
        String trimmed = webhookUrl.trim();
        addressPolicy.validateUrl(trimmed);
        return trimmed;
    }

    public Project getBySlug(String slug) {
        return projectRepository.findBySlug(slug)
                .orElseThrow(() -> new ResourceNotFoundException("Project not found: " + slug));
    }
}
