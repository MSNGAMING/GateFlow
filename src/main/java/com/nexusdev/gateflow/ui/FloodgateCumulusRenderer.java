package com.nexusdev.gateflow.ui;

import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.model.ClientPlatform;
import com.nexusdev.gateflow.model.OnboardingSession;
import com.nexusdev.gateflow.model.RoleDefinition;
import com.nexusdev.gateflow.model.RuleEntry;
import com.nexusdev.gateflow.utils.TextUtil;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.geysermc.cumulus.form.CustomForm;
import org.geysermc.cumulus.form.ModalForm;
import org.geysermc.cumulus.form.SimpleForm;
import org.geysermc.floodgate.api.FloodgateApi;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Native Bedrock Edition renderer backed by Floodgate + Cumulus Forms.
 * Uses ModalForm (Stage 1), CustomForm (Stage 2), and SimpleForm (Stage 3).
 */
public final class FloodgateCumulusRenderer implements OnboardingUiAdapter {

    private final Plugin plugin;

    public FloodgateCumulusRenderer(Plugin plugin) {
        this.plugin = plugin;
    }

    public boolean isBedrockPlayer(UUID uuid) {
        FloodgateApi api = FloodgateApi.getInstance();
        return api != null && api.isFloodgatePlayer(uuid);
    }

    @Override
    public ClientPlatform platform() {
        return ClientPlatform.BEDROCK;
    }

    @Override
    public void openRules(Player player, OnboardingSession session, GateFlowConfig config, UiCallbacks callbacks) {
        UUID uuid = player.getUniqueId();
        boolean previewMode = session.isPreviewMode();
        GateFlowConfig.RulesContent rules = config.rulesContent();

        ModalForm form = ModalForm.builder()
                .title(TextUtil.toBedrockFormText(rules.title()))
                .content(buildRulesBody(rules, config.rulesVersion()))
                .button1(TextUtil.toBedrockFormText(rules.acceptButton()))
                .button2(TextUtil.toBedrockFormText(rules.declineButton()))
                .validResultHandler((modalForm, response) -> dispatchToPlayer(uuid, () -> {
                    if (response.clickedFirst()) {
                        callbacks.onRulesAccepted(uuid);
                    } else {
                        callbacks.onRulesDeclined(uuid);
                    }
                }))
                .closedOrInvalidResultHandler((modalForm, response) ->
                        dispatchToPlayer(uuid, () -> callbacks.onUiDismissed(uuid, previewMode)))
                .build();

        sendForm(uuid, form);
    }

    @Override
    public void openReadOnlyRules(Player player, GateFlowConfig config) {
        UUID uuid = player.getUniqueId();
        GateFlowConfig.RulesContent rules = config.rulesContent();

        ModalForm form = ModalForm.builder()
                .title(TextUtil.toBedrockFormText(rules.title()))
                .content(buildRulesBody(rules, config.rulesVersion()))
                .button1(TextUtil.toBedrockFormText("<green>Understood</green>"))
                .button2(TextUtil.toBedrockFormText("<gray>Close</gray>"))
                .build();

        sendForm(uuid, form);
    }

    @Override
    public void openQuiz(Player player, OnboardingSession session, GateFlowConfig config, UiCallbacks callbacks) {
        UUID uuid = player.getUniqueId();
        boolean previewMode = session.isPreviewMode();
        GateFlowConfig.QuizContent quizContent = config.quizContent();
        List<OnboardingSession.PreparedQuizQuestion> questions = session.activeQuiz();

        CustomForm.Builder builder = CustomForm.builder()
                .title(TextUtil.toBedrockFormText(quizContent.title()));

        int componentIndex = 0;
        String desc = TextUtil.toBedrockFormText(quizContent.description());
        if (!desc.isBlank()) {
            builder.label(desc);
            componentIndex++;
        }

        List<Integer> dropdownComponentIndices = new ArrayList<>(questions.size());
        for (int i = 0; i < questions.size(); i++) {
            OnboardingSession.PreparedQuizQuestion prepared = questions.get(i);
            String questionLabel = TextUtil.toBedrockFormText(
                    "<gold><bold>Q" + (i + 1) + ":</bold></gold> <white>" + escapeMiniMessage(prepared.source().prompt()) + "</white>"
            );
            builder.dropdown(questionLabel, prepared.presentedOptions());
            dropdownComponentIndices.add(componentIndex++);
        }

        CustomForm form = builder
                .validResultHandler((customForm, response) -> {
                    List<Integer> chosen = new ArrayList<>(dropdownComponentIndices.size());
                    for (int idx : dropdownComponentIndices) {
                        chosen.add(response.asDropdown(idx));
                    }
                    dispatchToPlayer(uuid, () -> callbacks.onQuizSubmitted(uuid, chosen));
                })
                .closedOrInvalidResultHandler((customForm, response) ->
                        dispatchToPlayer(uuid, () -> callbacks.onUiDismissed(uuid, previewMode)))
                .build();

        sendForm(uuid, form);
    }

    @Override
    public void openRoleSelection(Player player, OnboardingSession session, GateFlowConfig config, UiCallbacks callbacks) {
        UUID uuid = player.getUniqueId();
        boolean previewMode = session.isPreviewMode();
        GateFlowConfig.RolesContent rolesContent = config.rolesContent();
        List<RoleDefinition> orderedRoles = rolesContent.orderedRoles();

        SimpleForm.Builder builder = SimpleForm.builder()
                .title(TextUtil.toBedrockFormText(rolesContent.title()))
                .content(TextUtil.toBedrockFormText(rolesContent.description()));

        for (RoleDefinition role : orderedRoles) {
            String buttonLabel = TextUtil.toBedrockFormText(role.displayName())
                    + "\n"
                    + TextUtil.toBedrockFormText("<gray>" + escapeMiniMessage(role.description()) + "</gray>");
            builder.button(buttonLabel);
        }

        SimpleForm form = builder
                .validResultHandler((simpleForm, response) -> {
                    int clickedId = response.clickedButtonId();
                    if (clickedId < 0 || clickedId >= orderedRoles.size()) {
                        dispatchToPlayer(uuid, () -> callbacks.onUiDismissed(uuid, previewMode));
                        return;
                    }
                    String selectedRoleId = orderedRoles.get(clickedId).id();
                    dispatchToPlayer(uuid, () -> callbacks.onRoleSelected(uuid, selectedRoleId));
                })
                .closedOrInvalidResultHandler((simpleForm, response) ->
                        dispatchToPlayer(uuid, () -> callbacks.onUiDismissed(uuid, previewMode)))
                .build();

        sendForm(uuid, form);
    }

    private void sendForm(UUID uuid, org.geysermc.cumulus.form.Form form) {
        FloodgateApi api = FloodgateApi.getInstance();
        if (api == null) {
            plugin.getLogger().warning("FloodgateApi unavailable when attempting to send Cumulus form to " + uuid);
            return;
        }
        api.sendForm(uuid, form);
    }

    private void dispatchToPlayer(UUID uuid, Runnable action) {
        Player online = Bukkit.getPlayer(uuid);
        if (online == null || !online.isOnline()) {
            return;
        }
        online.getScheduler().run(plugin, task -> {
            if (online.isOnline()) {
                action.run();
            }
        }, null);
    }

    private String buildRulesBody(GateFlowConfig.RulesContent rules, int version) {
        StringBuilder sb = new StringBuilder();
        sb.append(TextUtil.toBedrockFormText(rules.subtitle()))
                .append(" (v").append(version).append(")\n\n");
        for (RuleEntry entry : rules.entries()) {
            sb.append(TextUtil.toBedrockFormText("<aqua><bold>" + escapeMiniMessage(entry.title()) + "</bold></aqua>"))
                    .append("\n")
                    .append(TextUtil.toBedrockFormText("<gray>" + escapeMiniMessage(entry.body()) + "</gray>"))
                    .append("\n\n");
        }
        return sb.toString().trim();
    }

    private static String escapeMiniMessage(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.replace("<", "\\<");
    }
}