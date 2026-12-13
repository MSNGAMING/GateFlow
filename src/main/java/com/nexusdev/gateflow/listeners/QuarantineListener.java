package com.nexusdev.gateflow.listeners;

import com.nexusdev.gateflow.config.ConfigManager;
import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.managers.OnboardingSessionManager;
import com.nexusdev.gateflow.model.ClientPlatform;
import com.nexusdev.gateflow.model.LocationSnapshot;
import com.nexusdev.gateflow.model.OnboardingSession;
import com.nexusdev.gateflow.ui.OnboardingUiRouter;
import com.nexusdev.gateflow.utils.TextUtil;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Event-only quarantine and join-lifecycle listener.
 * Never mutates walk speed, fly speed, attributes, or potion effects.
 */
public final class QuarantineListener implements Listener {

    private final Plugin plugin;
    private final ConfigManager configManager;
    private final OnboardingSessionManager sessionManager;
    private final OnboardingUiRouter uiRouter;

    public QuarantineListener(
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

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAsyncPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        sessionManager.preloadRecordAsync(event.getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        GateFlowConfig cfg = configManager.get();

        String bypassPerm = cfg.quarantineSettings().bypassPermission();
        boolean hasBypass = !bypassPerm.isBlank() && player.hasPermission(bypassPerm);
        ClientPlatform platform = uiRouter.detectPlatform(uuid);
        LocationSnapshot joinLocation = LocationSnapshot.fromLocation(player.getLocation());

        sessionManager.evaluateJoin(uuid, player.getName(), platform, joinLocation, hasBypass)
                .thenAccept(result -> {
                    if (!result.requiresOnboarding()) {
                        return;
                    }
                    player.getScheduler().run(plugin, task -> {
                        if (!player.isOnline() || !sessionManager.isQuarantined(uuid)) {
                            return;
                        }
                        beginQuarantineFlow(player, platform, result.reacceptanceOnly());
                    }, null);
                });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        sessionManager.cleanupPlayer(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (!sessionManager.isQuarantined(uuid)) {
            return;
        }
        // Allow free camera rotation (yaw/pitch); restrict positional displacement only.
        if (!event.hasChangedPosition()) {
            return;
        }

        Location from = event.getFrom();
        Location to = event.getTo();
        Location anchor = sessionManager.getActiveSession(uuid)
                .map(OnboardingSession::anchorLocation)
                .flatMap(LocationSnapshot::resolve)
                .filter(loc -> loc.getWorld().equals(from.getWorld()))
                .orElse(from);

        event.setTo(new Location(
                anchor.getWorld(),
                anchor.getX(),
                anchor.getY(),
                anchor.getZ(),
                to.getYaw(),
                to.getPitch()
        ));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAsyncChat(AsyncChatEvent event) {
        GateFlowConfig cfg = configManager.get();
        if (!cfg.quarantineSettings().blockChat()) {
            return;
        }
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (!sessionManager.isQuarantined(uuid)) {
            return;
        }

        event.setCancelled(true);
        long now = System.currentTimeMillis();
        long cooldownMs = cfg.quarantineSettings().chatReminderCooldownSeconds() * 1000L;

        Optional<OnboardingSession> optSession = sessionManager.getActiveSession(uuid);
        if (optSession.isEmpty() || optSession.get().tryConsumeChatReminderCooldown(now, cooldownMs)) {
            uiRouter.sendPrefixed(player, "quarantine-chat-blocked");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommandPreprocess(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (!sessionManager.isQuarantined(uuid)) {
            return;
        }

        String rawMessage = event.getMessage().trim();
        String baseCommand = extractBaseCommand(rawMessage);
        GateFlowConfig cfg = configManager.get();

        if (!cfg.quarantineSettings().commandWhitelist().contains(baseCommand)) {
            event.setCancelled(true);
            uiRouter.sendPrefixed(player, "quarantine-command-blocked");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player victim && sessionManager.isQuarantined(victim.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (event.getEntity() instanceof Player victim && sessionManager.isQuarantined(victim.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (event.getDamager() instanceof Player attacker && sessionManager.isQuarantined(attacker.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (event.getDamager() instanceof Projectile projectile
                && projectile.getShooter() instanceof Player shooter
                && sessionManager.isQuarantined(shooter.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (sessionManager.isQuarantined(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (sessionManager.isQuarantined(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (sessionManager.isQuarantined(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        if (sessionManager.isQuarantined(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityPickupItem(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && sessionManager.isQuarantined(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        if (sessionManager.isQuarantined(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player && sessionManager.isQuarantined(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /**
     * Initiates onboarding spawn warp (if enabled), version notice, delayed initial UI open,
     * and the resilient periodic reprompt loop for Java clients.
     */
    public void beginQuarantineFlow(Player player, ClientPlatform platform, boolean reacceptanceOnly) {
        UUID uuid = player.getUniqueId();
        GateFlowConfig cfg = configManager.get();

        if (cfg.quarantineSettings().onboardingSpawnEnabled()) {
            Optional<Location> spawnLoc = cfg.quarantineSettings().onboardingSpawn().resolve();
            if (spawnLoc.isPresent()) {
                Location target = spawnLoc.get();
                sessionManager.getActiveSession(uuid)
                        .ifPresent(session -> session.setAnchorLocation(LocationSnapshot.fromLocation(target)));
                player.teleportAsync(target);
            } else {
                plugin.getLogger().warning("Configured quarantine.onboarding-spawn world '"
                        + cfg.quarantineSettings().onboardingSpawn().worldName() + "' is not loaded.");
            }
        }

        if (reacceptanceOnly) {
            uiRouter.sendPrefixed(player, "rules-updated-notice",
                    Placeholder.unparsed("version", String.valueOf(cfg.rulesVersion())));
        }

        long delayTicks = platform == ClientPlatform.BEDROCK
                ? cfg.clientSettings().bedrockJoinDelayTicks()
                : cfg.clientSettings().javaJoinDelayTicks();

        uiRouter.scheduleOpenCurrentStage(player, delayTicks);

        if (platform == ClientPlatform.JAVA) {
            startJavaRepromptLoop(player);
        }
    }

    private void startJavaRepromptLoop(Player player) {
        UUID uuid = player.getUniqueId();
        long intervalTicks = Math.max(100L, configManager.get().clientSettings().javaRepromptIntervalSeconds() * 20L);

        player.getScheduler().runAtFixedRate(plugin, task -> {
            if (!player.isOnline() || !sessionManager.isQuarantined(uuid)) {
                task.cancel();
                return;
            }
            Optional<OnboardingSession> optSession = sessionManager.getActiveSession(uuid);
            if (optSession.isEmpty()) {
                task.cancel();
                return;
            }
            long now = System.currentTimeMillis();
            long intervalMillis = configManager.get().clientSettings().javaRepromptIntervalSeconds() * 1000L;
            if (now - optSession.get().lastPromptSentMillis() >= intervalMillis) {
                GateFlowConfig.Messages msgs = configManager.get().messages();
                player.sendMessage(TextUtil.prefixed(msgs.prefix(), msgs.raw("quarantine-reminder")));
            }
        }, null, intervalTicks, intervalTicks);
    }

    private static String extractBaseCommand(String rawMessage) {
        if (rawMessage.isEmpty()) {
            return "";
        }
        int spaceIdx = rawMessage.indexOf(' ');
        String firstToken = (spaceIdx == -1 ? rawMessage : rawMessage.substring(0, spaceIdx)).toLowerCase(Locale.ROOT);
        if (!firstToken.startsWith("/")) {
            firstToken = "/" + firstToken;
        }
        // Normalize namespaced commands like /gateflow:onboarding -> /onboarding
        int colonIdx = firstToken.indexOf(':');
        if (colonIdx > 1 && colonIdx + 1 < firstToken.length()) {
            return "/" + firstToken.substring(colonIdx + 1);
        }
        return firstToken;
    }
}