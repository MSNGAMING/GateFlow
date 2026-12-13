package com.nexusdev.gateflow.config;

import com.nexusdev.gateflow.model.LocationSnapshot;
import com.nexusdev.gateflow.model.QuizQuestion;
import com.nexusdev.gateflow.model.RoleDefinition;
import com.nexusdev.gateflow.model.RuleEntry;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class ConfigManager {

    private final JavaPlugin plugin;
    private final Logger logger;
    private final File configFile;
    private final File onboardingFile;

    private volatile GateFlowConfig current;

    public ConfigManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.configFile = new File(plugin.getDataFolder(), "config.yml");
        this.onboardingFile = new File(plugin.getDataFolder(), "onboarding.yml");
    }

    public synchronized GateFlowConfig loadOrReload() {
        ensureDefaultResources();

        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(configFile);
        YamlConfiguration onb = YamlConfiguration.loadConfiguration(onboardingFile);

        int rulesVersion = Math.max(1, cfg.getInt("rules-version", 1));
        boolean reacceptRequiresQuiz = cfg.getBoolean("reaccept-requires-quiz", false);

        boolean quizEnabled = cfg.getBoolean("stages.quiz-enabled", true);
        boolean rolePickerEnabled = cfg.getBoolean("stages.role-picker-enabled", true);

        GateFlowConfig.QuizSettings quizSettings = parseQuizSettings(cfg);
        GateFlowConfig.ClientSettings clientSettings = parseClientSettings(cfg);
        GateFlowConfig.QuarantineSettings quarantineSettings = parseQuarantineSettings(cfg);
        GateFlowConfig.StorageSettings storageSettings = parseStorageSettings(cfg);
        GateFlowConfig.DiscordSettings discordSettings = parseDiscordSettings(cfg);
        GateFlowConfig.Messages messages = parseMessages(cfg);

        GateFlowConfig.RulesContent rulesContent = parseRulesContent(onb);
        GateFlowConfig.QuizContent quizContent = parseQuizContent(onb);
        GateFlowConfig.RolesContent rolesContent = parseRolesContent(onb);

        if (quizEnabled && quizContent.pool().isEmpty()) {
            logger.warning("[Config] stages.quiz-enabled is true, but onboarding.yml has no valid quiz questions. Disabling quiz stage safely.");
            quizEnabled = false;
        }
        if (quizEnabled && quizSettings.questionCount() > quizContent.pool().size()) {
            logger.warning("[Config] quiz.question-count (" + quizSettings.questionCount()
                    + ") exceeds valid quiz pool size (" + quizContent.pool().size()
                    + "). Clamping to " + quizContent.pool().size() + ".");
            quizSettings = new GateFlowConfig.QuizSettings(
                    quizContent.pool().size(),
                    quizSettings.shuffleOptions(),
                    quizSettings.maxAttempts(),
                    quizSettings.failAction(),
                    quizSettings.cooldownSeconds()
            );
        }
        if (rolePickerEnabled && rolesContent.orderedRoles().isEmpty()) {
            logger.warning("[Config] stages.role-picker-enabled is true, but onboarding.yml defines no valid roles. Disabling role picker stage safely.");
            rolePickerEnabled = false;
        }

        GateFlowConfig snapshot = new GateFlowConfig(
                rulesVersion,
                reacceptRequiresQuiz,
                quizEnabled,
                rolePickerEnabled,
                quizSettings,
                clientSettings,
                quarantineSettings,
                storageSettings,
                discordSettings,
                messages,
                rulesContent,
                quizContent,
                rolesContent
        );

        this.current = snapshot;
        logger.info("Loaded GateFlow config (rules-version=" + rulesVersion
                + ", rules=" + rulesContent.entries().size()
                + ", quizPool=" + quizContent.pool().size()
                + ", roles=" + rolesContent.orderedRoles().size() + ").");
        return snapshot;
    }

    public GateFlowConfig get() {
        GateFlowConfig snapshot = this.current;
        if (snapshot == null) {
            throw new IllegalStateException("GateFlow ConfigManager has not been loaded yet.");
        }
        return snapshot;
    }

    /**
     * Atomically increments rules-version in config.yml, writes to disk, and refreshes the snapshot.
     */
    public synchronized int incrementRulesVersion() throws IOException {
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(configFile);
        int nextVersion = Math.max(1, cfg.getInt("rules-version", 1)) + 1;
        cfg.set("rules-version", nextVersion);
        cfg.save(configFile);
        loadOrReload();
        return nextVersion;
    }

    private void ensureDefaultResources() {
        if (!plugin.getDataFolder().exists() && !plugin.getDataFolder().mkdirs()) {
            logger.severe("Could not create plugin data directory: " + plugin.getDataFolder().getAbsolutePath());
        }
        if (!configFile.exists()) {
            plugin.saveResource("config.yml", false);
        }
        if (!onboardingFile.exists()) {
            plugin.saveResource("onboarding.yml", false);
        }
    }

    private GateFlowConfig.QuizSettings parseQuizSettings(YamlConfiguration cfg) {
        int questionCount = Math.max(1, cfg.getInt("quiz.question-count", 3));
        boolean shuffleOptions = cfg.getBoolean("quiz.shuffle-options", true);
        int maxAttempts = Math.max(1, cfg.getInt("quiz.max-attempts", 3));
        String actionRaw = cfg.getString("quiz.fail-action", "COOLDOWN").trim().toUpperCase(Locale.ROOT);
        GateFlowConfig.QuizFailAction failAction;
        try {
            failAction = GateFlowConfig.QuizFailAction.valueOf(actionRaw);
        } catch (IllegalArgumentException ex) {
            logger.warning("[Config] Invalid quiz.fail-action '" + actionRaw + "'. Defaulting to COOLDOWN.");
            failAction = GateFlowConfig.QuizFailAction.COOLDOWN;
        }
        int cooldownSeconds = Math.max(3, cfg.getInt("quiz.cooldown-seconds", 15));
        return new GateFlowConfig.QuizSettings(questionCount, shuffleOptions, maxAttempts, failAction, cooldownSeconds);
    }

    private GateFlowConfig.ClientSettings parseClientSettings(YamlConfiguration cfg) {
        long javaJoinDelay = Math.max(1L, cfg.getLong("clients.java.join-delay-ticks", 10L));
        int javaRepromptSeconds = Math.max(5, cfg.getInt("clients.java.reprompt-interval-seconds", 12));
        int javaMaxDismissals = Math.max(0, cfg.getInt("clients.java.max-dismissals", 0));

        long bedrockJoinDelay = Math.max(5L, cfg.getLong("clients.bedrock.join-delay-ticks", 30L));
        long bedrockReopenDelay = Math.max(5L, cfg.getLong("clients.bedrock.reopen-delay-ticks", 40L));
        int bedrockMaxDismissals = Math.max(1, cfg.getInt("clients.bedrock.max-dismissals", 5));

        return new GateFlowConfig.ClientSettings(
                javaJoinDelay,
                javaRepromptSeconds,
                javaMaxDismissals,
                bedrockJoinDelay,
                bedrockReopenDelay,
                bedrockMaxDismissals
        );
    }

    private GateFlowConfig.QuarantineSettings parseQuarantineSettings(YamlConfiguration cfg) {
        String bypassPerm = cfg.getString("quarantine.bypass-permission", "gateflow.bypass").trim();
        boolean blockChat = cfg.getBoolean("quarantine.block-chat", true);
        int chatCooldown = Math.max(1, cfg.getInt("quarantine.chat-reminder-cooldown-seconds", 3));

        Set<String> whitelist = new HashSet<>();
        for (String rawCmd : cfg.getStringList("quarantine.command-whitelist")) {
            if (rawCmd == null || rawCmd.isBlank()) {
                continue;
            }
            String normalized = rawCmd.trim().toLowerCase(Locale.ROOT);
            if (!normalized.startsWith("/")) {
                normalized = "/" + normalized;
            }
            whitelist.add(normalized);
        }
        // Always ensure /onboarding and /rules remain reachable during quarantine
        whitelist.add("/onboarding");
        whitelist.add("/rules");

        boolean onboardingSpawnEnabled = cfg.getBoolean("quarantine.onboarding-spawn.enabled", false);
        LocationSnapshot onboardingSpawn = parseLocationSnapshot(cfg.getConfigurationSection("quarantine.onboarding-spawn"));

        boolean completionSpawnEnabled = cfg.getBoolean("quarantine.completion-spawn.enabled", false);
        LocationSnapshot completionSpawn = parseLocationSnapshot(cfg.getConfigurationSection("quarantine.completion-spawn"));

        return new GateFlowConfig.QuarantineSettings(
                bypassPerm,
                blockChat,
                chatCooldown,
                Collections.unmodifiableSet(whitelist),
                onboardingSpawnEnabled,
                onboardingSpawn,
                completionSpawnEnabled,
                completionSpawn
        );
    }

    private LocationSnapshot parseLocationSnapshot(ConfigurationSection section) {
        if (section == null) {
            return LocationSnapshot.fromNamedWorld("world", 0.5, 65.0, 0.5, 0.0f, 0.0f);
        }
        String world = section.getString("world", "world");
        double x = section.getDouble("x", 0.5);
        double y = section.getDouble("y", 65.0);
        double z = section.getDouble("z", 0.5);
        float yaw = (float) section.getDouble("yaw", 0.0);
        float pitch = (float) section.getDouble("pitch", 0.0);
        return LocationSnapshot.fromNamedWorld(world, x, y, z, yaw, pitch);
    }

    private GateFlowConfig.StorageSettings parseStorageSettings(YamlConfiguration cfg) {
        String sqliteFile = cfg.getString("storage.sqlite-file", "gateflow.db").trim();
        if (sqliteFile.isEmpty()) {
            sqliteFile = "gateflow.db";
        }
        int poolSize = Math.max(1, Math.min(8, cfg.getInt("storage.pool-size", 4)));
        long connTimeout = Math.max(1000L, cfg.getLong("storage.connection-timeout-ms", 5000L));
        int busyTimeout = Math.max(1000, cfg.getInt("storage.busy-timeout-ms", 5000));
        return new GateFlowConfig.StorageSettings(sqliteFile, poolSize, connTimeout, busyTimeout);
    }

    private GateFlowConfig.DiscordSettings parseDiscordSettings(YamlConfiguration cfg) {
        boolean enabled = cfg.getBoolean("discord.enabled", false);
        String webhookUrl = cfg.getString("discord.webhook-url", "").trim();
        if (enabled && (webhookUrl.isEmpty() || !webhookUrl.startsWith("https://"))) {
            logger.warning("[Config] discord.enabled is true but discord.webhook-url is invalid. Disabling Discord webhook notifications.");
            enabled = false;
        }
        String serverName = cfg.getString("discord.server-name", "Survival SMP");
        boolean notifyComplete = cfg.getBoolean("discord.notify-on-complete", true);
        boolean notifyDecline = cfg.getBoolean("discord.notify-on-decline", true);
        boolean notifyQuizFail = cfg.getBoolean("discord.notify-on-quiz-fail", true);
        return new GateFlowConfig.DiscordSettings(enabled, webhookUrl, serverName, notifyComplete, notifyDecline, notifyQuizFail);
    }

    private GateFlowConfig.Messages parseMessages(YamlConfiguration cfg) {
        ConfigurationSection section = cfg.getConfigurationSection("messages");
        Map<String, String> map = new HashMap<>();
        String prefix = "<aqua><bold>GateFlow</bold></aqua> <dark_gray>»</dark_gray> ";
        if (section != null) {
            prefix = section.getString("prefix", prefix);
            for (String key : section.getKeys(false)) {
                String value = section.getString(key);
                if (value != null) {
                    map.put(key, value);
                }
            }
        } else {
            logger.warning("[Config] Missing 'messages' section in config.yml; fallback strings will be used.");
        }
        return new GateFlowConfig.Messages(prefix, Collections.unmodifiableMap(map));
    }

    private GateFlowConfig.RulesContent parseRulesContent(YamlConfiguration onb) {
        String title = onb.getString("rules.title", "<aqua><bold>Server Rules</bold></aqua>");
        String subtitle = onb.getString("rules.subtitle", "<gray>Please read and accept the rules below.</gray>");
        String acceptButton = onb.getString("rules.accept-button", "<green><bold>Accept Rules</bold></green>");
        String declineButton = onb.getString("rules.decline-button", "<red><bold>Decline</bold></red>");
        String declineKickReason = onb.getString("rules.decline-kick-reason", "<red>You must accept the server rules to play.</red>");

        List<RuleEntry> rules = new ArrayList<>();
        var rawEntries = onb.getMapList("rules.entries");
        for (int i = 0; i < rawEntries.size(); i++) {
            Map<?, ?> entry = rawEntries.get(i);
            String id = stringValue(entry.get("id"), "rule-" + (i + 1));
            String entryTitle = stringValue(entry.get("title"), "");
            String body = stringValue(entry.get("body"), "");
            if (entryTitle.isBlank() || body.isBlank()) {
                logger.warning("[Onboarding] Skipping malformed rule entry at index " + i + " (missing title or body).");
                continue;
            }
            rules.add(new RuleEntry(id, entryTitle, body));
        }

        if (rules.isEmpty()) {
            logger.warning("[Onboarding] No valid rules found in onboarding.yml! Inserting default safety rule.");
            rules.add(new RuleEntry("default-rule", "1. Respect Players & Staff", "Play fairly and follow staff instructions."));
        }

        return new GateFlowConfig.RulesContent(title, subtitle, acceptButton, declineButton, declineKickReason, List.copyOf(rules));
    }

    private GateFlowConfig.QuizContent parseQuizContent(YamlConfiguration onb) {
        String title = onb.getString("quiz.title", "<gold><bold>Rules Quiz</bold></gold>");
        String description = onb.getString("quiz.description", "<gray>Answer correctly to continue.</gray>");
        String submitButton = onb.getString("quiz.submit-button", "<green><bold>Submit</bold></green>");

        List<QuizQuestion> pool = new ArrayList<>();
        var rawPool = onb.getMapList("quiz.pool");
        for (int i = 0; i < rawPool.size(); i++) {
            Map<?, ?> entry = rawPool.get(i);
            String id = stringValue(entry.get("id"), "question-" + (i + 1));
            String question = stringValue(entry.get("question"), "");
            Object rawOptions = entry.get("options");
            List<String> options = new ArrayList<>();
            if (rawOptions instanceof List<?> list) {
                for (Object item : list) {
                    if (item != null && !item.toString().isBlank()) {
                        options.add(item.toString().trim());
                    }
                }
            }
            int correctIndex = intValue(entry.get("correct-index"), -1);

            if (question.isBlank() || options.size() < 2 || correctIndex < 0 || correctIndex >= options.size()) {
                logger.warning("[Onboarding] Skipping invalid quiz question '" + id + "' (check question text, options count >= 2, and 0-based correct-index).");
                continue;
            }
            pool.add(new QuizQuestion(id, question, options, correctIndex));
        }

        return new GateFlowConfig.QuizContent(title, description, submitButton, List.copyOf(pool));
    }

    private GateFlowConfig.RolesContent parseRolesContent(YamlConfiguration onb) {
        String title = onb.getString("roles.title", "<green><bold>Choose Your Playstyle</bold></green>");
        String description = onb.getString("roles.description", "<gray>Select a starting role and kit.</gray>");

        Map<String, RoleDefinition> rolesById = new LinkedHashMap<>();
        ConfigurationSection optionsSection = onb.getConfigurationSection("roles.options");
        Registry<Enchantment> enchantmentRegistry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);

        if (optionsSection != null) {
            for (String roleId : optionsSection.getKeys(false)) {
                ConfigurationSection roleSection = optionsSection.getConfigurationSection(roleId);
                if (roleSection == null) {
                    continue;
                }
                String normalizedId = roleId.trim().toLowerCase(Locale.ROOT);
                String displayName = roleSection.getString("display-name", roleId);
                String desc = roleSection.getString("description", "");
                String lpGroup = roleSection.getString("luckperms-group", "");
                List<String> commands = roleSection.getStringList("console-commands");

                List<RoleDefinition.KitItemSpec> kitItems = new ArrayList<>();
                var rawItems = roleSection.getMapList("starter-kit");
                for (Map<?, ?> rawItem : rawItems) {
                    String matName = stringValue(rawItem.get("material"), "").toUpperCase(Locale.ROOT);
                    Material material = Material.matchMaterial(matName);
                    if (material == null || material.isAir()) {
                        logger.warning("[Onboarding] Invalid starter-kit material '" + matName + "' in role '" + normalizedId + "'. Skipping item.");
                        continue;
                    }
                    int amount = Math.max(1, Math.min(material.getMaxStackSize(), intValue(rawItem.get("amount"), 1)));
                    String itemName = stringValue(rawItem.get("name"), null);

                    List<String> lore = new ArrayList<>();
                    if (rawItem.get("lore") instanceof List<?> rawLore) {
                        for (Object line : rawLore) {
                            if (line != null) {
                                lore.add(line.toString());
                            }
                        }
                    }

                    Map<Enchantment, Integer> enchants = new HashMap<>();
                    if (rawItem.get("enchantments") instanceof Map<?, ?> rawEnchants) {
                        for (Map.Entry<?, ?> enchEntry : rawEnchants.entrySet()) {
                            String enchKey = stringValue(enchEntry.getKey(), "").toLowerCase(Locale.ROOT);
                            NamespacedKey key = NamespacedKey.fromString(enchKey);
                            if (key == null) {
                                logger.warning("[Onboarding] Malformed enchantment key '" + enchKey + "' in role '" + normalizedId + "'.");
                                continue;
                            }
                            Enchantment enchantment = enchantmentRegistry.get(key);
                            if (enchantment == null) {
                                logger.warning("[Onboarding] Unknown enchantment '" + enchKey + "' in role '" + normalizedId + "'.");
                                continue;
                            }
                            int level = Math.max(1, intValue(enchEntry.getValue(), 1));
                            enchants.put(enchantment, level);
                        }
                    }

                    kitItems.add(new RoleDefinition.KitItemSpec(material, amount, itemName, lore, enchants));
                }

                rolesById.put(normalizedId, new RoleDefinition(normalizedId, displayName, desc, lpGroup, commands, kitItems));
            }
        } else {
            logger.log(Level.WARNING, "[Onboarding] Missing 'roles.options' section in onboarding.yml.");
        }

        List<RoleDefinition> ordered = List.copyOf(rolesById.values());
        return new GateFlowConfig.RolesContent(title, description, Collections.unmodifiableMap(rolesById), ordered);
    }

    private static String stringValue(Object raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String str = raw.toString().trim();
        return str.isEmpty() ? fallback : str;
    }

    private static int intValue(Object raw, int fallback) {
        if (raw instanceof Number number) {
            return number.intValue();
        }
        if (raw instanceof String str) {
            try {
                return Integer.parseInt(str.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}