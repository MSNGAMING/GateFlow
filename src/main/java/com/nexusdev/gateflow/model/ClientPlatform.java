package com.nexusdev.gateflow.model;

import java.util.Locale;

public enum ClientPlatform {
    JAVA("Java"),
    BEDROCK("Bedrock");

    private final String displayName;

    ClientPlatform(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public static ClientPlatform fromDatabaseValue(String value) {
        if (value == null || value.isBlank()) {
            return JAVA;
        }
        try {
            return ClientPlatform.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return JAVA;
        }
    }
}