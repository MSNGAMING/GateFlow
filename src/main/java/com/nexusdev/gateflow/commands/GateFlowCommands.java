package com.nexusdev.gateflow.commands;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.nexusdev.gateflow.config.ConfigManager;
import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.listeners.QuarantineListener;
import com.nexusdev.gateflow.managers.OnboardingSessionManager;
import com.nexusdev.gateflow.model.ClientPlatform;
import com.nexusdev.gateflow.model.LocationSnapshot;
import com.nexusdev.gateflow.model.OnboardingStage;
import com.nexusdev.gateflow.model.PlayerOnboardingRecord;
import com.nexusdev.gateflow.ui.OnboardingUiRouter;
import com.nexusdev.gateflow.utils.TextUtil;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.resolvers.PlayerProfileListResolver;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

/**
 * Registers all GateFlow commands natively via Paper's Brigadier LifecycleEvents API.
 */
public final class GateFlowCommands {

    private static final String ADMIN_PERMISSION = "gateflow.admin";
    private static final DateTimeFormatter TIMESTAMP_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z")
            .withZone(ZoneId.systemDefault());

    private final JavaPlugin plugin;
    private final ConfigManager configManager;
    private final OnboardingSessionManager sessionManager;
    private final OnboardingUiRouter uiRouter;
    private final QuarantineListener quarantineListener;

    public GateFlowCommands(
            JavaPlugin plugin,
            ConfigManager configManager,
            OnboardingSessionManager sessionManager,
            OnboardingUiRouter uiRouter,
            QuarantineListener quarantineListener
    ) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.sessionManager = sessionManager;
        this.uiRouter = uiRouter;
        this.quarantineListener = quarantineListener;
    }

    public void register() {
        plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
            Commands registrar = event.registrar();
            registrar.register(buildRulesCommand(), "View the server rules", List.of());
            registrar.register(buildOnboardingCommand(), "Re-open your current onboarding screen", List.of());
            registrar.register(buildGateCommand(), "GateFlow administrative gateway commands", List.of("gateflow"));
        });
    }

    private LiteralCommandNode<CommandSourceStack> buildRulesCommand() {
        return Commands.literal("rules")
                .executes(ctx -> {
                    Player player = requirePlayer(ctx.getSource());
                    if (player == null) {
                        return Command.SINGLE_SUCCESS;
                    }
                    player.getScheduler().run(plugin, task -> {
                        if (player.isOnline()) {
                            uiRouter.openReadOnlyRules(player);
                        }
                    }, null);
                    return Command.SINGLE_SUCCESS;
                })
                .build();
    }

    private LiteralCommandNode<CommandSourceStack> buildOnboardingCommand() {
        return Commands.literal("onboarding")
                .executes(ctx -> {
                    Player player = requirePlayer(ctx.getSource());
                    if (player == null) {
                        return Command.SINGLE_SUCCESS;
                    }
                    player.getScheduler().run(plugin, task -> {
                        if (!player.isOnline()) {
                            return;
                        }
                        if (!sessionManager.isQuarantined(player.getUniqueId())) {
                            uiRouter.sendPrefixed(player, "already-verified",
                                    Placeholder.unparsed("version", String.valueOf(configManager.get().rulesVersion())));
                            return;
                        }
                        boolean opened = uiRouter.openCurrentStage(player);
                        if (!opened) {
                            uiRouter.sendPrefixed(player, "loading-profile");
                        }
                    }, null);
                    return Command.SINGLE_SUCCESS;
                })
                .build();
    }

    private LiteralCommandNode<CommandSourceStack> buildGateCommand() {
        return Commands.literal("gate")
                .requires(source -> source.getSender().hasPermission(ADMIN_PERMISSION))
                .then(Commands.literal("admin")
                        .requires(source -> source.getSender().hasPermission(ADMIN_PERMISSION))
                        .then(Commands.literal("status")
                                .then(Commands.argument("player", ArgumentTypes.playerProfiles())
                                        .executes(this::executeStatus)))
                        .then(Commands.literal("reset")
                                .then(Commands.argument("player", ArgumentTypes.playerProfiles())
                                        .executes(ctx -> executeReset(ctx, false))
                                        .then(Commands.argument("keepKit", BoolArgumentType.bool())
                                                .executes(ctx -> executeReset(ctx, BoolArgumentType.getBool(ctx, "keepKit"))))))
                        .then(Commands.literal("test")
                                .then(Commands.argument("stage", StringArgumentType.word())
                                        .suggests((ctx, builder) -> {
                                            String input = builder.getRemaining().toLowerCase(Locale.ROOT);
                                            for (String option : List.of("rules", "quiz", "roles")) {
                                                if (option.startsWith(input)) {
                                                    builder.suggest(option);
                                                }
                                            }
                                            return builder.buildFuture();
                                        })
                                        .executes(this::executeTestStage)))
                        .then(Commands.literal("bumpversion")
                                .executes(this::executeBumpVersion))
                        .then(Commands.literal("reload")
                                .executes(this::executeReload)))
                .build();
    }

    private int executeStatus(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSender sender = ctx.getSource().getSender();
        PlayerProfile profile = resolveSingleProfile(ctx, sender);
        if (profile == null) {
            return Command.SINGLE_SUCCESS;
        }

        CompletableFuture<Optional<PlayerOnboardingRecord>> lookup = profile.getId() != null
                ? sessionManager.lookupRecord(profile.getId())
                : sessionManager.lookupRecordByName(profile.getName());

        String displayTarget = profile.getName() != null ? profile.getName() : String.valueOf(profile.getId());

        lookup.whenComplete((optRecord, err) -> {
            if (err != null) {
                plugin.getLogger().log(Level.SEVERE, "Error fetching onboarding status for " + displayTarget, err);
                sendAdminPrefixed(sender, "<red>Database error while inspecting <yellow>" + escape(displayTarget) + "</yellow>. Check console.</red>");
                return;
            }
            if (optRecord.isEmpty()) {
                sendAdminPrefixed(sender, "<yellow>No onboarding record found in SQLite for <white>" + escape(displayTarget) + "</white>.</yellow>");
                return;
            }

            PlayerOnboardingRecord rec = optRecord.get();
            GateFlowConfig cfg = configManager.get();
            boolean verified = rec.isFullyVerified(
                    cfg.rulesVersion(),
                    cfg.quizEnabled(),
                    cfg.reacceptRequiresQuiz(),
                    cfg.rolePickerEnabled()
            );
            boolean quarantined = sessionManager.isQuarantined(rec.uuid());
            String completedStr = rec.completedAt() > 0L
                    ? TIMESTAMP_FMT.format(Instant.ofEpochMilli(rec.completedAt()))
                    : "Never";
            String roleStr = (rec.selectedRole() == null || rec.selectedRole().isBlank()) ? "None" : rec.selectedRole();

            sender.sendMessage(TextUtil.parse(
                    cfg.messages().prefix() + "<aqua><bold>Status for " + escape(rec.username()) + "</bold></aqua>\n"
                            + "<dark_gray>├</dark_gray> <gray>UUID:</gray> <white>" + rec.uuid() + "</white>\n"
                            + "<dark_gray>├</dark_gray> <gray>Platform:</gray> <aqua>" + rec.clientPlatform().displayName() + "</aqua>\n"
                            + "<dark_gray>├</dark_gray> <gray>Verified:</gray> " + (verified ? "<green>Yes</green>" : "<red>No</red>")
                            + (quarantined ? " <yellow>(Quarantined)</yellow>" : "") + "\n"
                            + "<dark_gray>├</dark_gray> <gray>Rules Version:</gray> <yellow>v" + rec.acceptedRulesVersion()
                            + "</yellow> <dark_gray>(required v" + cfg.rulesVersion() + ")</dark_gray>\n"
                            + "<dark_gray>├</dark_gray> <gray>Quiz Passed:</gray> " + (rec.quizPassed() ? "<green>Yes</green>" : "<red>No</red>") + "\n"
                            + "<dark_gray>├</dark_gray> <gray>Selected Role:</gray> <gold>" + escape(roleStr) + "</gold>\n"
                            + "<dark_gray>├</dark_gray> <gray>Starter Claimed:</gray> " + (rec.starterClaimed() ? "<green>Yes</green>" : "<gray>No</gray>") + "\n"
                            + "<dark_gray>└</dark_gray> <gray>Completed At:</gray> <white>" + completedStr + "</white>"
            ));
        });

        return Command.SINGLE_SUCCESS;
    }

    private int executeReset(CommandContext<CommandSourceStack> ctx, boolean keepKit) throws CommandSyntaxException {
        CommandSender sender = ctx.getSource().getSender();
        PlayerProfile profile = resolveSingleProfile(ctx, sender);
        if (profile == null) {
            return Command.SINGLE_SUCCESS;
        }

        UUID targetUuid = profile.getId();
        String targetName = profile.getName() != null ? profile.getName() : String.valueOf(targetUuid);

        if (targetUuid == null) {
            sendAdminPrefixed(sender, "<red>Could not resolve a UUID for <yellow>" + escape(targetName) + "</yellow>.</red>");
            return Command.SINGLE_SUCCESS;
        }

        sessionManager.resetPlayer(targetUuid, keepKit).whenComplete((optReset, err) -> {
            if (err != null) {
                plugin.getLogger().log(Level.SEVERE, "Failed to reset onboarding record for " + targetName, err);
                sendAdminPrefixed(sender, "<red>Database error while resetting <yellow>" + escape(targetName) + "</yellow>.</red>");
                return;
            }
            if (optReset.isEmpty()) {
                sendAdminPrefixed(sender, "<yellow>No existing SQLite record found for <white>" + escape(targetName) + "</white>.</yellow>");
                return;
            }

            sendAdminPrefixed(sender, "<green>Reset onboarding state for <yellow>" + escape(optReset.get().username())
                    + "</yellow> <gray>(keepKit=" + keepKit + ")</gray>.</green>");

            Player onlineTarget = Bukkit.getPlayer(targetUuid);
            if (onlineTarget != null && onlineTarget.isOnline()) {
                onlineTarget.getScheduler().run(plugin, task -> {
                    if (!onlineTarget.isOnline()) {
                        return;
                    }
                    GateFlowConfig cfg = configManager.get();
                    String bypassPerm = cfg.quarantineSettings().bypassPermission();
                    boolean hasBypass = !bypassPerm.isBlank() && onlineTarget.hasPermission(bypassPerm);
                    ClientPlatform platform = uiRouter.detectPlatform(targetUuid);
                    LocationSnapshot loc = LocationSnapshot.fromLocation(onlineTarget.getLocation());

                    sessionManager.evaluateJoin(targetUuid, onlineTarget.getName(), platform, loc, hasBypass)
                            .thenAccept(eval -> {
                                if (!eval.requiresOnboarding()) {
                                    return;
                                }
                                onlineTarget.getScheduler().run(plugin, innerTask -> {
                                    if (onlineTarget.isOnline() && sessionManager.isQuarantined(targetUuid)) {
                                        quarantineListener.beginQuarantineFlow(onlineTarget, platform, eval.reacceptanceOnly());
                                    }
                                }, null);
                            });
                }, null);
            }
        });

        return Command.SINGLE_SUCCESS;
    }

    private int executeTestStage(CommandContext<CommandSourceStack> ctx) {
        Player player = requirePlayer(ctx.getSource());
        if (player == null) {
            return Command.SINGLE_SUCCESS;
        }

        String rawStage = StringArgumentType.getString(ctx, "stage").trim().toLowerCase(Locale.ROOT);
        GateFlowConfig cfg = configManager.get();
        OnboardingStage stage;

        switch (rawStage) {
            case "1", "rules" -> stage = OnboardingStage.RULES;
            case "2", "quiz" -> {
                if (cfg.quizContent().pool().isEmpty()) {
                    sendAdminPrefixed(player, "<red>Cannot preview quiz: onboarding.yml has no valid quiz questions.</red>");
                    return Command.SINGLE_SUCCESS;
                }
                stage = OnboardingStage.QUIZ;
            }
            case "3", "role", "roles" -> {
                if (cfg.rolesContent().orderedRoles().isEmpty()) {
                    sendAdminPrefixed(player, "<red>Cannot preview role picker: onboarding.yml defines no valid roles.</red>");
                    return Command.SINGLE_SUCCESS;
                }
                stage = OnboardingStage.ROLE_SELECTION;
            }
            default -> {
                sendAdminPrefixed(player, "<red>Invalid stage '<yellow>" + escape(rawStage)
                        + "</yellow>'. Expected: <white>rules</white>, <white>quiz</white>, or <white>roles</white>.</red>");
                return Command.SINGLE_SUCCESS;
            }
        }

        player.getScheduler().run(plugin, task -> {
            if (player.isOnline()) {
                uiRouter.openStagePreview(player, stage);
            }
        }, null);
        return Command.SINGLE_SUCCESS;
    }

    private int executeBumpVersion(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();

        Bukkit.getAsyncScheduler().runNow(plugin, task -> {
            int newVersion;
            try {
                newVersion = configManager.incrementRulesVersion();
            } catch (IOException ex) {
                plugin.getLogger().log(Level.SEVERE, "Failed to write bumped rules-version to config.yml", ex);
                sendAdminPrefixed(sender, "<red>Failed to save updated rules-version to config.yml. Check console.</red>");
                return;
            }

            List<Player> onlinePlayers = new ArrayList<>(Bukkit.getOnlinePlayers());
            if (onlinePlayers.isEmpty()) {
                GateFlowConfig.Messages msgs = configManager.get().messages();
                sender.sendMessage(TextUtil.prefixed(msgs.prefix(), msgs.raw("version-bumped"),
                        Placeholder.unparsed("version", String.valueOf(newVersion)),
                        Placeholder.unparsed("count", "0")));
                return;
            }

            AtomicInteger promptedCount = new AtomicInteger(0);
            List<CompletableFuture<Void>> perPlayerFutures = new ArrayList<>(onlinePlayers.size());
            String bypassPerm = configManager.get().quarantineSettings().bypassPermission();

            for (Player target : onlinePlayers) {
                CompletableFuture<Void> playerFuture = new CompletableFuture<>();
                perPlayerFutures.add(playerFuture);

                boolean scheduled = target.getScheduler().run(plugin, entityTask -> {
                    try {
                        if (!target.isOnline()) {
                            return;
                        }
                        UUID uuid = target.getUniqueId();
                        boolean hasBypass = !bypassPerm.isBlank() && target.hasPermission(bypassPerm);
                        ClientPlatform platform = uiRouter.detectPlatform(uuid);
                        LocationSnapshot loc = LocationSnapshot.fromLocation(target.getLocation());

                        OnboardingSessionManager.OnlinePlayerSnapshot snapshot =
                                new OnboardingSessionManager.OnlinePlayerSnapshot(uuid, target.getName(), platform, loc, hasBypass);

                        List<UUID> transitioned = sessionManager.applyRulesVersionBump(newVersion, List.of(snapshot));
                        if (!transitioned.isEmpty()) {
                            promptedCount.incrementAndGet();
                            quarantineListener.beginQuarantineFlow(target, platform, true);
                        }
                    } finally {
                        playerFuture.complete(null);
                    }
                }, () -> playerFuture.complete(null)) != null;

                if (!scheduled) {
                    playerFuture.complete(null);
                }
            }

            CompletableFuture.allOf(perPlayerFutures.toArray(new CompletableFuture[0]))
                    .whenComplete((ignored, err) -> {
                        GateFlowConfig.Messages msgs = configManager.get().messages();
                        sender.sendMessage(TextUtil.prefixed(msgs.prefix(), msgs.raw("version-bumped"),
                                Placeholder.unparsed("version", String.valueOf(newVersion)),
                                Placeholder.unparsed("count", String.valueOf(promptedCount.get()))));
                    });
        });

        return Command.SINGLE_SUCCESS;
    }

    private int executeReload(CommandContext<CommandSourceStack> ctx) {
        CommandSender sender = ctx.getSource().getSender();
        Bukkit.getAsyncScheduler().runNow(plugin, task -> {
            try {
                configManager.loadOrReload();
                GateFlowConfig.Messages msgs = configManager.get().messages();
                sender.sendMessage(TextUtil.prefixed(msgs.prefix(), msgs.raw("reload-success")));
            } catch (Exception ex) {
                plugin.getLogger().log(Level.SEVERE, "Failed to reload GateFlow configuration", ex);
                sendAdminPrefixed(sender, "<red>Reload failed: " + escape(ex.getMessage()) + "</red>");
            }
        });
        return Command.SINGLE_SUCCESS;
    }

    private PlayerProfile resolveSingleProfile(CommandContext<CommandSourceStack> ctx, CommandSender sender) throws CommandSyntaxException {
        PlayerProfileListResolver resolver = ctx.getArgument("player", PlayerProfileListResolver.class);
        Collection<PlayerProfile> profiles = resolver.resolve(ctx.getSource());
        if (profiles.isEmpty()) {
            sendAdminPrefixed(sender, "<red>No matching player profile found.</red>");
            return null;
        }
        return profiles.iterator().next();
    }

    private Player requirePlayer(CommandSourceStack source) {
        if (source.getExecutor() instanceof Player player) {
            return player;
        }
        if (source.getSender() instanceof Player player) {
            return player;
        }
        sendAdminPrefixed(source.getSender(), "<red>This command can only be executed by an in-game player.</red>");
        return null;
    }

    private void sendAdminPrefixed(CommandSender sender, String miniMessageBody) {
        sender.sendMessage(TextUtil.prefixed(configManager.get().messages().prefix(), miniMessageBody));
    }

    private static String escape(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        return input.replace("<", "\\<");
    }
}