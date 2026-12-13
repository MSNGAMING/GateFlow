package com.nexusdev.gateflow.model;

import java.util.UUID;

/**
 * Immutable persistence record mirroring the `onboarding_records` SQLite table.
 * Separates `acceptedRulesVersion` from `starterClaimed` so rules version bumps
 * never allow role re-selection or starter-kit duplication.
 */
public record PlayerOnboardingRecord(
        UUID uuid,
        String username,
        int acceptedRulesVersion,
        boolean quizPassed,
        String selectedRole,
        boolean starterClaimed,
        long completedAt,
        ClientPlatform clientPlatform
) {
    public static PlayerOnboardingRecord createNew(UUID uuid, String username, ClientPlatform platform) {
        return new PlayerOnboardingRecord(
                uuid,
                username,
                0,
                false,
                null,
                false,
                0L,
                platform
        );
    }

    public boolean hasAcceptedRules(int requiredVersion) {
        return acceptedRulesVersion >= requiredVersion;
    }

    public boolean isFullyVerified(int requiredVersion, boolean quizEnabled, boolean reacceptRequiresQuiz, boolean rolePickerEnabled) {
        if (!hasAcceptedRules(requiredVersion)) {
            return false;
        }
        if (quizEnabled && !quizPassed) {
            return false;
        }
        if (rolePickerEnabled && !starterClaimed && (selectedRole == null || selectedRole.isBlank())) {
            return false;
        }
        return completedAt > 0L;
    }

    public boolean isReturningPlayer() {
        return completedAt > 0L || starterClaimed;
    }

    public PlayerOnboardingRecord withIdentity(String updatedUsername, ClientPlatform updatedPlatform) {
        return new PlayerOnboardingRecord(
                uuid,
                updatedUsername,
                acceptedRulesVersion,
                quizPassed,
                selectedRole,
                starterClaimed,
                completedAt,
                updatedPlatform
        );
    }

    public PlayerOnboardingRecord withAcceptedRules(int version) {
        return new PlayerOnboardingRecord(
                uuid,
                username,
                version,
                quizPassed,
                selectedRole,
                starterClaimed,
                completedAt,
                clientPlatform
        );
    }

    public PlayerOnboardingRecord withQuizPassed(boolean passed) {
        return new PlayerOnboardingRecord(
                uuid,
                username,
                acceptedRulesVersion,
                passed,
                selectedRole,
                starterClaimed,
                completedAt,
                clientPlatform
        );
    }

    public PlayerOnboardingRecord withCompleted(String roleId, boolean claimedStarter, long timestampMillis) {
        return new PlayerOnboardingRecord(
                uuid,
                username,
                acceptedRulesVersion,
                quizPassed,
                roleId,
                claimedStarter,
                timestampMillis,
                clientPlatform
        );
    }

    public PlayerOnboardingRecord reset(boolean keepStarterClaimed) {
        return new PlayerOnboardingRecord(
                uuid,
                username,
                0,
                false,
                keepStarterClaimed ? selectedRole : null,
                keepStarterClaimed && starterClaimed,
                0L,
                clientPlatform
        );
    }
}