package com.nexusdev.gateflow.config;

import com.nexusdev.gateflow.model.LocationSnapshot;
import com.nexusdev.gateflow.model.QuizQuestion;
import com.nexusdev.gateflow.model.RoleDefinition;
import com.nexusdev.gateflow.model.RuleEntry;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable configuration snapshot swapped atomically on reload.
 */
public record GateFlowConfig(
        int rulesVersion,
        boolean reacceptRequiresQuiz,
        boolean quizEnabled,
        boolean rolePickerEnabled,
        QuizSettings quizSettings,
        ClientSettings clientSettings,
        QuarantineSettings quarantineSettings,
        StorageSettings storageSettings,
        DiscordSettings discordSettings,
        Messages messages,
        RulesContent rulesContent,
        QuizContent quizContent,
        RolesContent rolesContent
) {
    public enum QuizFailAction {
        KICK,
        COOLDOWN
    }

    public record QuizSettings(
            int questionCount,
            boolean shuffleOptions,
            int maxAttempts,
            QuizFailAction failAction,
            int cooldownSeconds
    ) {
    }

    public record ClientSettings(
            long javaJoinDelayTicks,
            int javaRepromptIntervalSeconds,
            int javaMaxDismissals,
            long bedrockJoinDelayTicks,
            long bedrockReopenDelayTicks,
            int bedrockMaxDismissals
    ) {
    }

    public record QuarantineSettings(
            String bypassPermission,
            boolean blockChat,
            int chatReminderCooldownSeconds,
            Set<String> commandWhitelist,
            boolean onboardingSpawnEnabled,
            LocationSnapshot onboardingSpawn,
            boolean completionSpawnEnabled,
            LocationSnapshot completionSpawn
    ) {
    }

    public record StorageSettings(
            String sqliteFile,
            int poolSize,
            long connectionTimeoutMs,
            int busyTimeoutMs
    ) {
    }

    public record DiscordSettings(
            boolean enabled,
            String webhookUrl,
            String serverName,
            boolean notifyOnComplete,
            boolean notifyOnDecline,
            boolean notifyOnQuizFail
    ) {
    }

    public record Messages(
            String prefix,
            Map<String, String> entries
    ) {
        public String raw(String key) {
            return entries.getOrDefault(key, "<red>Missing message key: " + key + "</red>");
        }
    }

    public record RulesContent(
            String title,
            String subtitle,
            String acceptButton,
            String declineButton,
            String declineKickReason,
            List<RuleEntry> entries
    ) {
    }

    public record QuizContent(
            String title,
            String description,
            String submitButton,
            List<QuizQuestion> pool
    ) {
    }

    public record RolesContent(
            String title,
            String description,
            Map<String, RoleDefinition> rolesById,
            List<RoleDefinition> orderedRoles
    ) {
        public Optional<RoleDefinition> findRole(String id) {
            if (id == null || id.isBlank()) {
                return Optional.empty();
            }
            return Optional.ofNullable(rolesById.get(id.toLowerCase()));
        }
    }
}