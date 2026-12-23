package dev.pulseops.dto.project;

import jakarta.validation.constraints.Size;

/** A null or blank URL turns webhook alerts off. */
public record UpdateWebhookRequest(@Size(max = 255) String webhookUrl) {}
