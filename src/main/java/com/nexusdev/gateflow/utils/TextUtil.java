package com.nexusdev.gateflow.utils;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.Map;

public final class TextUtil {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final LegacyComponentSerializer BEDROCK_SECTION = LegacyComponentSerializer.builder()
            .character('\u00A7')
            .hexColors()
            .useUnusualXRepeatedCharacterHexFormat()
            .build();

    private TextUtil() {
    }

    public static Component parse(String miniMessage) {
        if (miniMessage == null || miniMessage.isEmpty()) {
            return Component.empty();
        }
        return MINI_MESSAGE.deserialize(miniMessage);
    }

    public static Component parse(String miniMessage, TagResolver... resolvers) {
        if (miniMessage == null || miniMessage.isEmpty()) {
            return Component.empty();
        }
        return MINI_MESSAGE.deserialize(miniMessage, resolvers);
    }

    public static Component parseWithPlaceholders(String miniMessage, Map<String, String> placeholders) {
        if (miniMessage == null || miniMessage.isEmpty()) {
            return Component.empty();
        }
        if (placeholders == null || placeholders.isEmpty()) {
            return MINI_MESSAGE.deserialize(miniMessage);
        }
        TagResolver.Builder builder = TagResolver.builder();
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            builder.resolver(Placeholder.unparsed(entry.getKey(), entry.getValue()));
        }
        return MINI_MESSAGE.deserialize(miniMessage, builder.build());
    }

    public static Component prefixed(String prefixMiniMessage, String bodyMiniMessage, TagResolver... resolvers) {
        return parse(prefixMiniMessage).append(parse(bodyMiniMessage, resolvers));
    }

    /**
     * Converts MiniMessage text into clean plain text for Discord embeds, logs, or Bedrock labels.
     */
    public static String toPlainText(String miniMessage) {
        return PLAIN.serialize(parse(miniMessage));
    }

    public static String toPlainText(Component component) {
        return PLAIN.serialize(component);
    }

    /**
     * Converts MiniMessage text into Bedrock-compatible formatting codes for Cumulus forms.
     * Uses Adventure's serializer rather than hardcoded legacy strings.
     */
    public static String toBedrockFormText(String miniMessage) {
        return BEDROCK_SECTION.serialize(parse(miniMessage));
    }
}