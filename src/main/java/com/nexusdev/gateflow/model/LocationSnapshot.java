package com.nexusdev.gateflow.model;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

import java.util.Optional;
import java.util.UUID;

/**
 * Immutable, Folia-safe snapshot of a world coordinate without holding strong World/Entity references.
 */
public record LocationSnapshot(
        UUID worldId,
        String worldName,
        double x,
        double y,
        double z,
        float yaw,
        float pitch
) {
    public static LocationSnapshot fromLocation(Location location) {
        World world = location.getWorld();
        if (world == null) {
            throw new IllegalArgumentException("Location must reference a loaded world.");
        }
        return new LocationSnapshot(
                world.getUID(),
                world.getName(),
                location.getX(),
                location.getY(),
                location.getZ(),
                location.getYaw(),
                location.getPitch()
        );
    }

    public static LocationSnapshot fromNamedWorld(String worldName, double x, double y, double z, float yaw, float pitch) {
        return new LocationSnapshot(null, worldName, x, y, z, yaw, pitch);
    }

    public Optional<Location> resolve() {
        World world = worldId != null ? Bukkit.getWorld(worldId) : null;
        if (world == null && worldName != null && !worldName.isBlank()) {
            world = Bukkit.getWorld(worldName);
        }
        if (world == null) {
            return Optional.empty();
        }
        return Optional.of(new Location(world, x, y, z, yaw, pitch));
    }
}