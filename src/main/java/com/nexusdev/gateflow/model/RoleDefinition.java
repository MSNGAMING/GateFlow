package com.nexusdev.gateflow.model;

import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;

import java.util.List;
import java.util.Map;

public record RoleDefinition(
        String id,
        String displayName,
        String description,
        String luckPermsGroup,
        List<String> consoleCommands,
        List<KitItemSpec> starterKit
) {
    public RoleDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("RoleDefinition id cannot be blank.");
        }
        displayName = (displayName == null || displayName.isBlank()) ? id : displayName;
        description = description == null ? "" : description;
        luckPermsGroup = luckPermsGroup == null ? "" : luckPermsGroup.trim();
        consoleCommands = consoleCommands == null ? List.of() : List.copyOf(consoleCommands);
        starterKit = starterKit == null ? List.of() : List.copyOf(starterKit);
    }

    public record KitItemSpec(
            Material material,
            int amount,
            String displayName,
            List<String> lore,
            Map<Enchantment, Integer> enchantments
    ) {
        public KitItemSpec {
            if (material == null || material.isAir()) {
                throw new IllegalArgumentException("KitItemSpec material must be a valid non-air item.");
            }
            if (amount <= 0) {
                throw new IllegalArgumentException("KitItemSpec amount must be positive.");
            }
            lore = lore == null ? List.of() : List.copyOf(lore);
            enchantments = enchantments == null ? Map.of() : Map.copyOf(enchantments);
        }
    }
}