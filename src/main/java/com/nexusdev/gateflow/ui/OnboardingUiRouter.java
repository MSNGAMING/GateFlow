package com.nexusdev.gateflow.ui;

import com.nexusdev.gateflow.config.ConfigManager;
import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.managers.OnboardingSessionManager;
import com.nexusdev.gateflow.model.ClientPlatform;
import com.nexusdev.gateflow.model.OnboardingSession;
import com.nexusdev.gateflow.model.OnboardingStage;
import com.nexusdev.gateflow.model.PlayerOnboardingRecord;
import com.nexusdev.gateflow.utils.TextUtil;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Central dual-client UI router and stage-transition coordinator.
 */
public final class OnboardingUiRouter implements OnboardingUiAdapter.UiCallbacks {

    /**
     * Hook implemented in Phase 3 to deliver completion rewards, completion spawn teleports,
     * and async Discord webhook notifications.
     */
    public interface OnboardingLifecycleHook {
        void onOnboardingCompleted(Player player, OnboardingSessionManager.CompletionOutcome outcome);

        void onRulesDeclined(Player player, ClientPlatform platform);

        void onQuizFailed(Player player, ClientPlatform platform, int maxAttempts, boolean kicked);
    }

    private final Plugin plugin;
    private final ConfigManager configManager;
    private final OnboardingSessionManager sessionManager;
    private final PaperDialogRenderer javaRenderer;
    private final FloodgateCumulusRenderer bedrockRenderer;

    private volatile OnboardingLifecycleHook lifecycleHook;

    public OnboardingUiRouter(
            Plugin plugin,
            ConfigManager configManager,
            OnboardingSessionManager sessionManager
    ) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.sessionManager = sessionManager;
        this.javaRenderer = new PaperDialogRenderer(plugin);

        if (Bukkit.getPluginManager().isPluginEnabled("floodgate")) {
            this.bedrockRenderer = new FloodgateCumulusRenderer(plugin);
            plugin.getLogger().info("Floodgate detected — Bedrock Cumulus Forms renderer enabled.");
        } else {
            this.bedrockRenderer = null;
            plugin.getLogger().info("Floodgate not detected — using Java Paper Dialog renderer only.");
        }
    }

    public void setLifecycleHook(OnboardingLifecycleHook lifecycleHook) {
        this.lifecycleHook = lifecycleHook;
    }

    public ClientPlatform detectPlatform(UUID uuid) {
        if (bedrockRenderer != null && bedrockRenderer.isBedrockPlayer(uuid)) {
            return ClientPlatform.BEDROCK;
        }
        return ClientPlatform.JAVA;
    }

    public OnboardingUiAdapter adapterFor(ClientPlatform platform) {
        if (platform == ClientPlatform.BEDROCK && bedrockRenderer != null) {
            return bedrockRenderer;
        }
        return javaRenderer;
    }

    /**
     * Opens the player's currently active onboarding stage after an optional entity-scheduler delay.
     */
    public void scheduleOpenCurrentStage(Player player, long delayTicks) {
        UUID uuid = player.getUniqueId();
        long safeDelay = Math.max(1L, delayTicks);
        player.getScheduler().runDelayed(plugin, task -> {
            if (!player.isOnline()) {
                return;
            }
            openCurrentStage(player);
        }, null, safeDelay);
    }

    /**
     * Immediately opens the UI matching the player's current OnboardingSession stage.
     */
    public boolean openCurrentStage(Player player) {
        UUID uuid = player.getUniqueId();
        Optional<OnboardingSession> optSession = sessionManager.getActiveSession(uuid);
        if (optSession.isEmpty()) {
            return false;
        }

        OnboardingSession session = optSession.get();
        GateFlowConfig cfg = configManager.get();

        if (session.stage() == OnboardingStage.COMPLETED || session.stage() == OnboardingStage.LOADING) {
            return false;
        }

        long cooldownRemaining = session.remainingCooldownSeconds(System.currentTimeMillis());
        if (!session.isPreviewMode() && session.stage() == OnboardingStage.QUIZ && cooldownRemaining > 0L) {
            sendPrefixed(player, "quiz-cooldown-active", Placeholder.unparsed("seconds", String.valueOf(cooldownRemaining)));
            return true;
        }

        session.markPromptSent(System.currentTimeMillis());
        OnboardingUiAdapter adapter = adapterFor(session.platform());

        switch (session.stage()) {
            case RULES -> adapter.openRules(player, session, cfg, this);
            case QUIZ -> adapter.openQuiz(player, session, cfg, this);
            case ROLE_SELECTION -> adapter.openRoleSelection(player, session, cfg, this);
            default -> {
                return false;
            }
        }
        return true;
    }

    /**
     * Opens the read-only rules dialog/form for `/rules`.
     */
    public void openReadOnlyRules(Player player) {
        ClientPlatform platform = detectPlatform(player.getUniqueId());
        adapterFor(platform).openReadOnlyRules(player, configManager.get());
    }

    /**
     * Opens a non-mutating preview of a single stage for `/gate admin test <stage>`.
     */
    public void openStagePreview(Player player, OnboardingStage stage) {
        ClientPlatform platform = detectPlatform(player.getUniqueId());
        OnboardingSession session = sessionManager.startPreviewSession(
                player.getUniqueId(),
                player.getName(),
                platform,
                stage,
                com.nexusdev.gateflow.model.LocationSnapshot.fromLocation(player.getLocation())
        );
        openCurrentStage(player);
    }

    @Override
    public void onRulesAccepted(UUID playerUuid) {
        Player player = Bukkit.getPlayer(playerUuid);
        if (player == null || !player.isOnline()) {
            return;
        }
        Optional<OnboardingSession> optSession = sessionManager.getActiveSession(playerUuid);
        if (optSession.isEmpty()) {
            return;
        }
        OnboardingSession session = optSession.get();
        GateFlowConfig cfg = configManager.get();

        long cooldownRemaining = session.remainingCooldownSeconds(System.currentTimeMillis());
        if (!session.isPreviewMode() && cooldownRemaining > 0L) {
            sendPrefixed(player, "quiz-cooldown-active", Placeholder.unparsed("seconds", String.valueOf(cooldownRemaining)));
            if (session.platform() == ClientPlatform.BEDROCK) {
                scheduleOpenCurrentStage(player, Math.max(20L, cooldownRemaining * 20L));
            }
            return;
        }

        OnboardingSessionManager.CompletionOutcome outcome = sessionManager.handleRulesAccepted(playerUuid);
        if (outcome.previewMode()) {
            sendPrefixed(player, "preview-complete");
            return;
        }

        if (outcome.completed()) {
            completePlayerFlow(player, outcome);
            return;
        }

        sendPrefixed(player, "rules-accepted");
        scheduleOpenCurrentStage(player, 2L);
    }

    @Override
    public void onRulesDeclined(UUID playerUuid) {
        Player player = Bukkit.getPlayer(playerUuid);
        if (player == null || !player.isOnline()) {
            return;
        }
        Optional<OnboardingSession> optSession = sessionManager.getActiveSession(playerUuid);
        if (optSession.isPresent() && optSession.get().isPreviewMode()) {
            sessionManager.handleRulesAccepted(playerUuid);
            sendPrefixed(player, "preview-complete");
            return;
        }

        ClientPlatform platform = optSession.map(OnboardingSession::platform).orElseGet(() -> detectPlatform(playerUuid));
        OnboardingLifecycleHook hook = this.lifecycleHook;
        if (hook != null) {
            hook.onRulesDeclined(player, platform);
        }

        GateFlowConfig cfg = configManager.get();
        player.kick(TextUtil.parse(cfg.rulesContent().declineKickReason()));
    }

    @Override
    public void onQuizSubmitted(UUID playerUuid, List<Integer> selectedIndices) {
        Player player = Bukkit.getPlayer(playerUuid);
        if (player == null || !player.isOnline()) {
            return;
        }
        Optional<OnboardingSession> optSession = sessionManager.getActiveSession(playerUuid);
        if (optSession.isEmpty()) {
            return;
        }
        ClientPlatform platform = optSession.get().platform();
        GateFlowConfig cfg = configManager.get();

        OnboardingSessionManager.QuizEvaluationOutcome result = sessionManager.handleQuizSubmission(playerUuid, selectedIndices);

        switch (result.status()) {
            case PREVIEW_PASSED -> sendPrefixed(player, "preview-complete");
            case PASSED -> {
                sendPrefixed(player, "quiz-passed",
                        Placeholder.unparsed("correct", String.valueOf(result.correctCount())),
                        Placeholder.unparsed("total", String.valueOf(result.totalQuestions())));
                OnboardingSessionManager.CompletionOutcome outcome = result.completionOutcome();
                if (outcome != null && outcome.completed()) {
                    completePlayerFlow(player, outcome);
                } else {
                    scheduleOpenCurrentStage(player, 2L);
                }
            }
            case RETRY -> {
                sendPrefixed(player, "quiz-retry",
                        Placeholder.unparsed("correct", String.valueOf(result.correctCount())),
                        Placeholder.unparsed("total", String.valueOf(result.totalQuestions())),
                        Placeholder.unparsed("remaining", String.valueOf(result.remainingAttempts())));
                scheduleOpenCurrentStage(player, platform == ClientPlatform.BEDROCK ? 10L : 2L);
            }
            case ON_COOLDOWN -> sendPrefixed(player, "quiz-cooldown-active",
                    Placeholder.unparsed("seconds", String.valueOf(result.cooldownSeconds())));
            case COOLDOWN_TO_RULES -> {
                OnboardingLifecycleHook hook = this.lifecycleHook;
                if (hook != null) {
                    hook.onQuizFailed(player, platform, cfg.quizSettings().maxAttempts(), false);
                }
                sendPrefixed(player, "quiz-cooldown-triggered",
                        Placeholder.unparsed("seconds", String.valueOf(result.cooldownSeconds())));
                scheduleOpenCurrentStage(player, platform == ClientPlatform.BEDROCK ? 20L : 5L);
            }
            case KICK -> {
                OnboardingLifecycleHook hook = this.lifecycleHook;
                if (hook != null) {
                    hook.onQuizFailed(player, platform, cfg.quizSettings().maxAttempts(), true);
                }
                player.kick(TextUtil.parse(
                        cfg.messages().raw("quiz-failed-kick"),
                        Placeholder.unparsed("max", String.valueOf(cfg.quizSettings().maxAttempts()))
                ));
            }
        }
    }

    @Override
    public void onRoleSelected(UUID playerUuid, String roleId) {
        Player player = Bukkit.getPlayer(playerUuid);
        if (player == null || !player.isOnline()) {
            return;
        }
        OnboardingSessionManager.CompletionOutcome outcome = sessionManager.handleRoleSelected(playerUuid, roleId);
        if (outcome.previewMode()) {
            sendPrefixed(player, "preview-complete");
            return;
        }
        if (outcome.selectedRole() != null) {
            sendPrefixed(player, "role-selected",
                    Placeholder.component("role", TextUtil.parse(outcome.selectedRole().displayName())));
        }
        completePlayerFlow(player, outcome);
    }

    @Override
    public void onUiDismissed(UUID playerUuid, boolean previewMode) {
        Player player = Bukkit.getPlayer(playerUuid);
        if (player == null || !player.isOnline()) {
            return;
        }
        if (previewMode) {
            sessionManager.getActiveSession(playerUuid)
                    .filter(OnboardingSession::isPreviewMode)
                    .ifPresent(s -> sessionManager.cleanupPlayer(playerUuid));
            sendPrefixed(player, "preview-complete");
            return;
        }

        Optional<OnboardingSession> optSession = sessionManager.getActiveSession(playerUuid);
        if (optSession.isEmpty() || !sessionManager.isQuarantined(playerUuid)) {
            return;
        }

        OnboardingSession session = optSession.get();
        GateFlowConfig cfg = configManager.get();
        OnboardingSessionManager.DismissalOutcome dismissal = sessionManager.recordDismissal(playerUuid);

        if (dismissal.shouldKick()) {
            player.kick(TextUtil.parse(cfg.messages().raw("dismissal-kick")));
            return;
        }

        if (dismissal.maxDismissals() > 0) {
            sendPrefixed(player, "dismissal-warning",
                    Placeholder.unparsed("dismissals", String.valueOf(dismissal.dismissCount())),
                    Placeholder.unparsed("max_dismissals", String.valueOf(dismissal.maxDismissals())));
        } else {
            sendPrefixed(player, "quarantine-reminder");
        }

        if (session.platform() == ClientPlatform.BEDROCK) {
            scheduleOpenCurrentStage(player, cfg.clientSettings().bedrockReopenDelayTicks());
        }
    }

    private void completePlayerFlow(Player player, OnboardingSessionManager.CompletionOutcome outcome) {
        GateFlowConfig cfg = configManager.get();
        if (outcome.firstTimeCompletion()) {
            sendPrefixed(player, "onboarding-complete");
        } else {
            PlayerOnboardingRecord rec = outcome.updatedRecord();
            int version = rec != null ? rec.acceptedRulesVersion() : cfg.rulesVersion();
            sendPrefixed(player, "reaccept-complete", Placeholder.unparsed("version", String.valueOf(version)));
        }

        OnboardingLifecycleHook hook = this.lifecycleHook;
        if (hook != null) {
            hook.onOnboardingCompleted(player, outcome);
        }
    }

    public void sendPrefixed(Player player, String messageKey, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... resolvers) {
        GateFlowConfig.Messages msgs = configManager.get().messages();
        player.sendMessage(TextUtil.prefixed(msgs.prefix(), msgs.raw(messageKey), resolvers));
    }
}