package com.nexusdev.gateflow.integrations;

import com.nexusdev.gateflow.config.ConfigManager;
import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.managers.OnboardingSessionManager;
import com.nexusdev.gateflow.model.ClientPlatform;
import com.nexusdev.gateflow.model.PlayerOnboardingRecord;
import com.nexusdev.gateflow.model.RoleDefinition;
import com.nexusdev.gateflow.utils.TextUtil;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Non-blocking Discord webhook logger running strictly on Paper/Folia's AsyncScheduler.
 */
public final class DiscordWebhookService {

    private static final int COLOR_SUCCESS = 0x22C55E;
    private static final int COLOR_INFO = 0x38BDF8;
    private static final int COLOR_WARNING = 0xF97316;
    private static final int COLOR_DANGER = 0xEF4444;

    private final Plugin plugin;
    private final ConfigManager configManager;
    private final Logger logger;
    private final HttpClient httpClient;

    public DiscordWebhookService(Plugin plugin, ConfigManager configManager) {
        this.plugin = plugin;
        this.configManager = configManager;
        this.logger = plugin.getLogger();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public void notifyOnboardingCompleted(Player player, OnboardingSessionManager.CompletionOutcome outcome) {
        if (outcome.previewMode()) {
            return;
        }
        GateFlowConfig cfg = configManager.get();
        GateFlowConfig.DiscordSettings discord = cfg.discordSettings();
        if (!discord.enabled() || !discord.notifyOnComplete()) {
            return;
        }

        PlayerOnboardingRecord record = outcome.updatedRecord();
        ClientPlatform platform = record != null ? record.clientPlatform() : ClientPlatform.JAVA;
        int rulesVersion = record != null ? record.acceptedRulesVersion() : cfg.rulesVersion();
        RoleDefinition role = outcome.selectedRole();
        String roleDisplay = role != null
                ? TextUtil.toPlainText(role.displayName()) + " (`" + role.id() + "`)"
                : (record != null && record.selectedRole() != null ? "`" + record.selectedRole() + "`" : "None");

        String title = outcome.firstTimeCompletion()
                ? "New Player Verified"
                : "Returning Player Accepted Updated Rules";
        int color = outcome.firstTimeCompletion() ? COLOR_SUCCESS : COLOR_INFO;

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Player", "`" + player.getName() + "`");
        fields.put("Platform", platformBadge(platform));
        fields.put("Playstyle Role", roleDisplay);
        fields.put("Rules Version", "v" + rulesVersion);
        fields.put("UUID", "`" + player.getUniqueId() + "`");

        sendEmbedAsync(discord.webhookUrl(), title, color, fields, discord.serverName());
    }

    public void notifyRulesDeclined(Player player, ClientPlatform platform) {
        GateFlowConfig cfg = configManager.get();
        GateFlowConfig.DiscordSettings discord = cfg.discordSettings();
        if (!discord.enabled() || !discord.notifyOnDecline()) {
            return;
        }

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Player", "`" + player.getName() + "`");
        fields.put("Platform", platformBadge(platform));
        fields.put("Rules Version", "v" + cfg.rulesVersion());
        fields.put("Action", "Disconnected (Rules Declined)");
        fields.put("UUID", "`" + player.getUniqueId() + "`");

        sendEmbedAsync(discord.webhookUrl(), "Player Declined Server Rules", COLOR_DANGER, fields, discord.serverName());
    }

    public void notifyQuizFailed(Player player, ClientPlatform platform, int maxAttempts, boolean kicked) {
        GateFlowConfig cfg = configManager.get();
        GateFlowConfig.DiscordSettings discord = cfg.discordSettings();
        if (!discord.enabled() || !discord.notifyOnQuizFail()) {
            return;
        }

        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("Player", "`" + player.getName() + "`");
        fields.put("Platform", platformBadge(platform));
        fields.put("Failed Attempts", String.valueOf(maxAttempts));
        fields.put("Action", kicked ? "Kicked from server" : "Returned to Stage 1 with cooldown");
        fields.put("UUID", "`" + player.getUniqueId() + "`");

        sendEmbedAsync(
                discord.webhookUrl(),
                kicked ? "Rules Quiz Failed (Kicked)" : "Rules Quiz Failed (Cooldown)",
                kicked ? COLOR_DANGER : COLOR_WARNING,
                fields,
                discord.serverName()
        );
    }

    private void sendEmbedAsync(
            String webhookUrl,
            String title,
            int color,
            Map<String, String> fields,
            String serverName
    ) {
        String payload = buildEmbedJson(title, color, fields, serverName);

        Bukkit.getAsyncScheduler().runNow(plugin, task -> {
            try {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(webhookUrl))
                        .timeout(Duration.ofSeconds(10))
                        .header("Content-Type", "application/json")
                        .header("User-Agent", "GateFlow-PaperPlugin/1.0")
                        .POST(HttpRequest.BodyPublishers.ofString(payload))
                        .build();

                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    logger.warning("Discord webhook returned HTTP " + response.statusCode() + ": " + response.body());
                }
            } catch (Exception ex) {
                logger.log(Level.WARNING, "Failed to dispatch GateFlow Discord webhook notification.", ex);
            }
        });
    }

    private static String platformBadge(ClientPlatform platform) {
        return platform == ClientPlatform.BEDROCK ? "Bedrock (Floodgate)" : "Java Edition";
    }

    private static String buildEmbedJson(
            String title,
            int color,
            Map<String, String> fields,
            String serverName
    ) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"embeds\":[{");
        sb.append("\"title\":\"").append(escapeJson(title)).append("\",");
        sb.append("\"color\":").append(color).append(",");
        sb.append("\"timestamp\":\"").append(Instant.now().toString()).append("\",");
        sb.append("\"footer\":{\"text\":\"").append(escapeJson("GateFlow • " + serverName)).append("\"},");
        sb.append("\"fields\":[");

        int idx = 0;
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            if (idx++ > 0) {
                sb.append(',');
            }
            sb.append("{\"name\":\"").append(escapeJson(entry.getKey())).append("\",");
            sb.append("\"value\":\"").append(escapeJson(entry.getValue())).append("\",");
            sb.append("\"inline\":").append(!entry.getKey().equals("UUID")).append('}');
        }

        sb.append("]}]}");
        return sb.toString();
    }

    private static String escapeJson(String input) {
        if (input == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(input.length() + 16);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}