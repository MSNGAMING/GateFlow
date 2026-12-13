package com.nexusdev.gateflow;

import com.nexusdev.gateflow.commands.GateFlowCommands;
import com.nexusdev.gateflow.config.ConfigManager;
import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.integrations.DiscordWebhookService;
import com.nexusdev.gateflow.integrations.GateFlowPlaceholderExpansion;
import com.nexusdev.gateflow.integrations.RewardService;
import com.nexusdev.gateflow.listeners.QuarantineListener;
import com.nexusdev.gateflow.managers.OnboardingSessionManager;
import com.nexusdev.gateflow.model.ClientPlatform;
import com.nexusdev.gateflow.storage.OnboardingRepository;
import com.nexusdev.gateflow.storage.SqliteOnboardingRepository;
import com.nexusdev.gateflow.ui.OnboardingUiRouter;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.logging.Level;

/**
 * GateFlow native Paper/Purpur/Folia entry point.
 * Strictly responsible for lifecycle wiring and graceful shutdown.
 */
public final class GateFlowPlugin extends JavaPlugin {

    private ConfigManager configManager;
    private OnboardingRepository repository;
    private OnboardingSessionManager sessionManager;
    private OnboardingUiRouter uiRouter;
    private RewardService rewardService;
    private DiscordWebhookService discordService;
    private QuarantineListener quarantineListener;
    private Object placeholderExpansion;

    @Override
    public void onEnable() {
        try {
            this.configManager = new ConfigManager(this);
            GateFlowConfig initialConfig = configManager.loadOrReload();

            this.repository = new SqliteOnboardingRepository(this, initialConfig.storageSettings());
            this.repository.initialize();

            this.sessionManager = new OnboardingSessionManager(configManager, repository, getLogger());
            this.uiRouter = new OnboardingUiRouter(this, configManager, sessionManager);
            this.rewardService = new RewardService(this, configManager);
            this.discordService = new DiscordWebhookService(this, configManager);

            this.uiRouter.setLifecycleHook(new OnboardingUiRouter.OnboardingLifecycleHook() {
                @Override
                public void onOnboardingCompleted(Player player, OnboardingSessionManager.CompletionOutcome outcome) {
                    rewardService.grantCompletionRewards(player, outcome);
                    discordService.notifyOnboardingCompleted(player, outcome);
                }

                @Override
                public void onRulesDeclined(Player player, ClientPlatform platform) {
                    discordService.notifyRulesDeclined(player, platform);
                }

                @Override
                public void onQuizFailed(Player player, ClientPlatform platform, int maxAttempts, boolean kicked) {
                    discordService.notifyQuizFailed(player, platform, maxAttempts, kicked);
                }
            });

            this.quarantineListener = new QuarantineListener(this, configManager, sessionManager, uiRouter);
            Bukkit.getPluginManager().registerEvents(quarantineListener, this);

            new GateFlowCommands(this, configManager, sessionManager, uiRouter, quarantineListener).register();

            registerPlaceholderExpansionIfPresent();

            getLogger().info("GateFlow v" + getPluginMeta().getVersion() + " enabled (Folia-safe, Paper Dialog + Floodgate Cumulus ready).");
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "Critical failure during GateFlow startup. Disabling plugin.", ex);
            Bukkit.getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        unregisterPlaceholderExpansionIfPresent();

        if (sessionManager != null) {
            sessionManager.shutdown();
        }
        if (repository != null) {
            repository.close();
        }

        getLogger().info("GateFlow disabled cleanly.");
    }

    private void registerPlaceholderExpansionIfPresent() {
        if (!Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            return;
        }
        PlaceholderBridge.register(this, configManager, sessionManager, uiRouter)
                .ifPresent(exp -> {
                    this.placeholderExpansion = exp;
                    getLogger().info("PlaceholderAPI detected — registered %gateflow_*% placeholders.");
                });
    }

    private void unregisterPlaceholderExpansionIfPresent() {
        if (this.placeholderExpansion != null) {
            PlaceholderBridge.unregister(this.placeholderExpansion);
            this.placeholderExpansion = null;
        }
    }

    /**
     * Classloader-isolated helper preventing NoClassDefFoundError when PlaceholderAPI is absent.
     */
    private static final class PlaceholderBridge {

        private static java.util.Optional<Object> register(
                GateFlowPlugin plugin,
                ConfigManager configManager,
                OnboardingSessionManager sessionManager,
                OnboardingUiRouter uiRouter
        ) {
            GateFlowPlaceholderExpansion expansion =
                    new GateFlowPlaceholderExpansion(plugin, configManager, sessionManager, uiRouter);
            if (expansion.register()) {
                return java.util.Optional.of(expansion);
            }
            plugin.getLogger().warning("PlaceholderAPI is installed, but GateFlowPlaceholderExpansion failed to register.");
            return java.util.Optional.empty();
        }

        private static void unregister(Object expansionObj) {
            if (expansionObj instanceof GateFlowPlaceholderExpansion expansion) {
                expansion.unregister();
            }
        }
    }
}