package com.nexusdev.gateflow.integrations;

import com.nexusdev.gateflow.config.ConfigManager;
import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.managers.OnboardingSessionManager;
import com.nexusdev.gateflow.model.RoleDefinition;
import com.nexusdev.gateflow.utils.TextUtil;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.node.types.InheritanceNode;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Handles post-onboarding reward fulfillment: PDC-tagged starter kits,
 * soft-hooked LuckPerms group assignment, global-region console commands,
 * and async completion spawn warps.
 */
public final class RewardService {

    private final Plugin plugin;
    private final ConfigManager configManager;
    private final Logger logger;
    private final NamespacedKey starterRoleKey;
    private final NamespacedKey starterOwnerKey;
    private final boolean luckPermsEnabled;

    public RewardService(Plugin plugin, ConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.logger = plugin.getLogger();
        this.starterRoleKey = new NamespacedKey(plugin, "starter_kit_role");
        this.starterOwnerKey = new NamespacedKey(plugin, "starter_kit_owner");
        this.luckPermsEnabled = Bukkit.getPluginManager().isPluginEnabled("LuckPerms");
        if (luckPermsEnabled) {
            logger.info("LuckPerms detected — automatic role group assignment enabled.");
        }
    }

    /**
     * Delivers all eligible completion rewards safely across Folia's scheduler boundaries.
     */
    public void grantCompletionRewards(Player player, OnboardingSessionManager.CompletionOutcome outcome) {
        if (outcome.previewMode() || !outcome.completed()) {
            return;
        }

        UUID uuid = player.getUniqueId();
        String playerName = player.getName();
        GateFlowConfig cfg = configManager.get();
        RoleDefinition role = outcome.selectedRole();

        if (outcome.grantStarterKit() && role != null) {
            if (!role.starterKit().isEmpty()) {
                deliverStarterKitOnEntityThread(player, role);
            }
            if (!role.luckPermsGroup().isBlank()) {
                assignLuckPermsGroup(uuid, playerName, role.luckPermsGroup());
            }
            if (!role.consoleCommands().isEmpty()) {
                dispatchConsoleCommands(playerName, uuid, role);
            }
        }

        if (outcome.firstTimeCompletion() && cfg.quarantineSettings().completionSpawnEnabled()) {
            Optional<Location> targetLoc = cfg.quarantineSettings().completionSpawn().resolve();
            if (targetLoc.isPresent()) {
                player.teleportAsync(targetLoc.get());
            } else {
                logger.warning("Configured quarantine.completion-spawn world '"
                        + cfg.quarantineSettings().completionSpawn().worldName() + "' is not loaded.");
            }
        }
    }

    private void deliverStarterKitOnEntityThread(Player player, RoleDefinition role) {
        UUID uuid = player.getUniqueId();
        List<ItemStack> items = buildKitItems(role, uuid);

        player.getScheduler().run(plugin, task -> {
            if (!player.isOnline()) {
                return;
            }
            boolean droppedOverflow = false;
            Location dropLocation = player.getLocation();

            for (ItemStack item : items) {
                Map<Integer, ItemStack> overflow = player.getInventory().addItem(item);
                if (!overflow.isEmpty()) {
                    droppedOverflow = true;
                    for (ItemStack leftover : overflow.values()) {
                        player.getWorld().dropItemNaturally(dropLocation, leftover);
                    }
                }
            }

            if (droppedOverflow) {
                GateFlowConfig.Messages msgs = configManager.get().messages();
                player.sendMessage(TextUtil.prefixed(msgs.prefix(), msgs.raw("kit-overflow-dropped")));
            }
        }, null);
    }

    private List<ItemStack> buildKitItems(RoleDefinition role, UUID ownerUuid) {
        List<ItemStack> stacks = new ArrayList<>(role.starterKit().size());
        for (RoleDefinition.KitItemSpec spec : role.starterKit()) {
            ItemStack stack = new ItemStack(spec.material(), spec.amount());
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                if (spec.displayName() != null && !spec.displayName().isBlank()) {
                    meta.displayName(TextUtil.parse(spec.displayName())
                            .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
                }
                if (!spec.lore().isEmpty()) {
                    List<Component> loreComponents = new ArrayList<>(spec.lore().size());
                    for (String line : spec.lore()) {
                        loreComponents.add(TextUtil.parse(line)
                                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE));
                    }
                    meta.lore(loreComponents);
                }
                for (Map.Entry<Enchantment, Integer> ench : spec.enchantments().entrySet()) {
                    meta.addEnchant(ench.getKey(), ench.getValue(), true);
                }

                PersistentDataContainer pdc = meta.getPersistentDataContainer();
                pdc.set(starterRoleKey, PersistentDataType.STRING, role.id());
                pdc.set(starterOwnerKey, PersistentDataType.STRING, ownerUuid.toString());
                stack.setItemMeta(meta);
            }
            stacks.add(stack);
        }
        return stacks;
    }

    private void assignLuckPermsGroup(UUID uuid, String playerName, String groupName) {
        if (!luckPermsEnabled) {
            logger.warning("Role requested LuckPerms group '" + groupName + "' for " + playerName
                    + ", but LuckPerms is not installed.");
            return;
        }
        LuckPermsBridge.addGroup(uuid, playerName, groupName, logger);
    }

    private void dispatchConsoleCommands(String playerName, UUID uuid, RoleDefinition role) {
        for (String template : role.consoleCommands()) {
            if (template == null || template.isBlank()) {
                continue;
            }
            String raw = template.trim();
            if (raw.startsWith("/")) {
                raw = raw.substring(1);
            }
            String resolved = raw
                    .replace("{player}", playerName)
                    .replace("{uuid}", uuid.toString())
                    .replace("{role}", role.id());

            Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
                boolean ok = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), resolved);
                if (!ok) {
                    logger.warning("Role console command returned false for " + playerName + ": /" + resolved);
                }
            });
        }
    }

    /**
     * Classloader-isolated bridge so LuckPerms classes are never touched unless LuckPerms is enabled.
     */
    private static final class LuckPermsBridge {

        private static void addGroup(UUID uuid, String playerName, String groupName, Logger logger) {
            try {
                LuckPerms api = LuckPermsProvider.get();
                Group group = api.getGroupManager().getGroup(groupName);
                if (group == null) {
                    logger.warning("LuckPerms group '" + groupName + "' does not exist; skipping group assignment for " + playerName + ".");
                    return;
                }
                InheritanceNode node = InheritanceNode.builder(groupName).build();
                api.getUserManager().modifyUser(uuid, user -> user.data().add(node))
                        .exceptionally(ex -> {
                            logger.log(Level.SEVERE, "Failed to assign LuckPerms group '" + groupName + "' to " + playerName, ex);
                            return null;
                        });
            } catch (IllegalStateException ex) {
                logger.log(Level.WARNING, "LuckPerms API is not ready yet; could not assign group '" + groupName + "' to " + playerName, ex);
            }
        }
    }
}