package com.nexusdev.gateflow.model;

import java.util.List;
import java.util.UUID;

/**
 * Thread-safe, per-player in-flight onboarding state keyed strictly by UUID.
 * Never retains a live Bukkit Player instance.
 */
public final class OnboardingSession {

    public record PreparedQuizQuestion(
            QuizQuestion source,
            List<String> presentedOptions,
            int correctPresentedIndex
    ) {
        public PreparedQuizQuestion {
            presentedOptions = List.copyOf(presentedOptions);
        }
    }

    private final UUID playerUuid;
    private final String username;
    private final ClientPlatform platform;
    private final boolean previewMode;
    private final boolean reacceptanceOnly;

    private volatile OnboardingStage stage;
    private volatile LocationSnapshot anchorLocation;
    private volatile List<PreparedQuizQuestion> activeQuiz = List.of();
    private volatile int quizAttempts;
    private volatile long quizCooldownUntilMillis;
    private volatile int dismissCount;
    private volatile long lastChatReminderMillis;
    private volatile long lastPromptSentMillis;

    public OnboardingSession(
            UUID playerUuid,
            String username,
            ClientPlatform platform,
            OnboardingStage initialStage,
            LocationSnapshot anchorLocation,
            boolean previewMode,
            boolean reacceptanceOnly
    ) {
        this.playerUuid = playerUuid;
        this.username = username;
        this.platform = platform;
        this.stage = initialStage;
        this.anchorLocation = anchorLocation;
        this.previewMode = previewMode;
        this.reacceptanceOnly = reacceptanceOnly;
    }

    public UUID playerUuid() {
        return playerUuid;
    }

    public String username() {
        return username;
    }

    public ClientPlatform platform() {
        return platform;
    }

    public boolean isPreviewMode() {
        return previewMode;
    }

    public boolean isReacceptanceOnly() {
        return reacceptanceOnly;
    }

    public OnboardingStage stage() {
        return stage;
    }

    public void setStage(OnboardingStage stage) {
        this.stage = stage;
    }

    public LocationSnapshot anchorLocation() {
        return anchorLocation;
    }

    public void setAnchorLocation(LocationSnapshot anchorLocation) {
        this.anchorLocation = anchorLocation;
    }

    public List<PreparedQuizQuestion> activeQuiz() {
        return activeQuiz;
    }

    public void setActiveQuiz(List<PreparedQuizQuestion> activeQuiz) {
        this.activeQuiz = List.copyOf(activeQuiz);
    }

    public synchronized int incrementQuizAttempts() {
        this.quizAttempts++;
        return this.quizAttempts;
    }

    public synchronized void resetQuizAttempts() {
        this.quizAttempts = 0;
    }

    public int quizAttempts() {
        return quizAttempts;
    }

    public long quizCooldownUntilMillis() {
        return quizCooldownUntilMillis;
    }

    public void setQuizCooldownUntilMillis(long quizCooldownUntilMillis) {
        this.quizCooldownUntilMillis = quizCooldownUntilMillis;
    }

    public long remainingCooldownSeconds(long nowMillis) {
        long diff = quizCooldownUntilMillis - nowMillis;
        if (diff <= 0L) {
            return 0L;
        }
        return (diff + 999L) / 1000L;
    }

    public synchronized int incrementDismissCount() {
        this.dismissCount++;
        return this.dismissCount;
    }

    public int dismissCount() {
        return dismissCount;
    }

    public synchronized boolean tryConsumeChatReminderCooldown(long nowMillis, long cooldownMillis) {
        if (nowMillis - lastChatReminderMillis < cooldownMillis) {
            return false;
        }
        lastChatReminderMillis = nowMillis;
        return true;
    }

    public long lastPromptSentMillis() {
        return lastPromptSentMillis;
    }

    public void markPromptSent(long nowMillis) {
        this.lastPromptSentMillis = nowMillis;
    }
}