package com.nexusdev.gateflow.integrations;

import com.nexusdev.gateflow.config.ConfigManager;
import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.managers.OnboardingSessionManager;
import com.nexusdev.gateflow.model.PlayerOnboardingRecord;
import com.nexusdev.gateflow.ui.OnboardingUiRouter;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * PlaceholderAPI soft-hook expansion for GateFlow verification state.
 */
public final class GateFlowPlaceholderExpansion extends PlaceholderExpansion {

    private final Plugin plugin;
    private final ConfigManager configManager;
    private final OnboardingSessionManager sessionManager;
    private final OnboardingUiRouter uiRouter;

    public GateFlowPlaceholderExpansion(
            Plugin plugin,
            ConfigManager configManager,
            OnboardingSessionManager sessionManager,
            OnboardingUiRouter uiRouter
    ) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.sessionManager = sessionManager;
        this.uiRouter = uiRouter;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "gateflow";
    }

    @Override
    public @NotNull String getAuthor() {
        return "NexusDev";
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public boolean canRegister() {
        return true;
    }

    @Override
    public @Nullable String onRequest(OfflinePlayer offlinePlayer, @NotNull String params) {
        if (offlinePlayer == null) {
            return "";
        }

        UUID uuid = offlinePlayer.getUniqueId();
        GateFlowConfig cfg = configManager.get();
        Optional<PlayerOnboardingRecord> optRecord = sessionManager.getCachedRecord(uuid);

        return switch (params.toLowerCase(Locale.ROOT)) {
            case "verified" -> resolveVerified(offlinePlayer, uuid, optRecord, cfg);
            case "rules_version" -> optRecord.map(r -> String.valueOf(r.acceptedRulesVersion())).orElse("0");
            case "role" -> optRecord
                    .map(PlayerOnboardingRecord::selectedRole)
                    .filter(r -> r != null && !r.isBlank())
                    .orElse("none");
            case "platform" -> optRecord
                    .map(r -> r.clientPlatform().displayName())
                    .orElseGet(() -> offlinePlayer.isOnline()
                            ? uiRouter.detectPlatform(uuid).displayName()
                            : "Unknown");
            default -> null;
        };
    }

    private String resolveVerified(
            OfflinePlayer offlinePlayer,
            UUID uuid,
            Optional<PlayerOnboardingRecord> optRecord,
            GateFlowConfig cfg
    ) {
        Player online = offlinePlayer.getPlayer();
        String bypassPerm = cfg.quarantineSettings().bypassPermission();
        if (online != null && !bypassPerm.isBlank() && online.hasPermission(bypassPerm)) {
            return "true";
        }
        if (sessionManager.isQuarantined(uuid)) {
            return "false";
        }
        boolean verified = optRecord
                .map(r -> r.isFullyVerified(
                        cfg.rulesVersion(),
                        cfg.quizEnabled(),
                        cfg.reacceptRequiresQuiz(),
                        cfg.rolePickerEnabled()
                ))
                .orElse(false);
        return String.valueOf(verified);
    }
}