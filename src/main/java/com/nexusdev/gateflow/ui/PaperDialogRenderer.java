package com.nexusdev.gateflow.ui;

import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.model.ClientPlatform;
import com.nexusdev.gateflow.model.OnboardingSession;
import com.nexusdev.gateflow.model.RoleDefinition;
import com.nexusdev.gateflow.model.RuleEntry;
import com.nexusdev.gateflow.utils.TextUtil;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.plugin.Plugin;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Native Java Edition renderer backed strictly by Paper 26.3's Dialog API.
 */
public final class PaperDialogRenderer implements OnboardingUiAdapter {

    private static final int BODY_WIDTH = 340;
    private static final int INPUT_WIDTH = 320;
    private static final int BUTTON_WIDTH = 155;
    private static final int ROLE_BUTTON_WIDTH = 220;
    private static final Duration CALLBACK_LIFETIME = Duration.ofMinutes(15);

    private final Plugin plugin;

    public PaperDialogRenderer(Plugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public ClientPlatform platform() {
        return ClientPlatform.JAVA;
    }

    @Override
    public void openRules(Player player, OnboardingSession session, GateFlowConfig config, UiCallbacks callbacks) {
        UUID uuid = player.getUniqueId();
        GateFlowConfig.RulesContent rules = config.rulesContent();

        List<DialogBody> bodies = buildRulesBodies(rules, config.rulesVersion());

        ActionButton acceptButton = ActionButton.builder(TextUtil.parse(rules.acceptButton()))
                .tooltip(TextUtil.parse("<green>Confirm you have read and accept rules v" + config.rulesVersion() + "</green>"))
                .width(BUTTON_WIDTH)
                .action(DialogAction.customClick(
                        (view, audience) -> dispatchToPlayer(uuid, () -> callbacks.onRulesAccepted(uuid)),
                        singleUseOptions()
                ))
                .build();

        ActionButton declineButton = ActionButton.builder(TextUtil.parse(rules.declineButton()))
                .tooltip(TextUtil.parse("<red>Declining will disconnect you from the server</red>"))
                .width(BUTTON_WIDTH)
                .action(DialogAction.customClick(
                        (view, audience) -> dispatchToPlayer(uuid, () -> callbacks.onRulesDeclined(uuid)),
                        singleUseOptions()
                ))
                .build();

        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(TextUtil.parse(rules.title()))
                        .body(bodies)
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .build())
                .type(DialogType.confirmation(acceptButton, declineButton))
        );

        showDialogSafely(player, dialog);
    }

    @Override
    public void openReadOnlyRules(Player player, GateFlowConfig config) {
        GateFlowConfig.RulesContent rules = config.rulesContent();
        List<DialogBody> bodies = buildRulesBodies(rules, config.rulesVersion());

        ActionButton closeButton = ActionButton.builder(TextUtil.parse("<gray><bold>Close</bold></gray>"))
                .width(BUTTON_WIDTH)
                .build();

        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(TextUtil.parse(rules.title()))
                        .body(bodies)
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .build())
                .type(DialogType.notice(closeButton))
        );

        showDialogSafely(player, dialog);
    }

    @Override
    public void openQuiz(Player player, OnboardingSession session, GateFlowConfig config, UiCallbacks callbacks) {
        UUID uuid = player.getUniqueId();
        GateFlowConfig.QuizContent quizContent = config.quizContent();
        List<OnboardingSession.PreparedQuizQuestion> questions = session.activeQuiz();

        List<DialogBody> bodies = new ArrayList<>();
        bodies.add(DialogBody.plainMessage(TextUtil.parse(quizContent.description()), BODY_WIDTH));

        List<DialogInput> inputs = new ArrayList<>(questions.size());
        for (int qIdx = 0; qIdx < questions.size(); qIdx++) {
            OnboardingSession.PreparedQuizQuestion prepared = questions.get(qIdx);
            String key = "q_" + qIdx;

            bodies.add(DialogBody.plainMessage(
                    TextUtil.parse("<gold><bold>Q" + (qIdx + 1) + ".</bold></gold> <white>" + escapeMiniMessage(prepared.source().prompt()) + "</white>"),
                    BODY_WIDTH
            ));

            List<SingleOptionDialogInput.OptionEntry> entries = new ArrayList<>(prepared.presentedOptions().size());
            for (int optIdx = 0; optIdx < prepared.presentedOptions().size(); optIdx++) {
                String optionText = prepared.presentedOptions().get(optIdx);
                entries.add(SingleOptionDialogInput.OptionEntry.create(
                        String.valueOf(optIdx),
                        Component.text(optionText),
                        optIdx == 0
                ));
            }

            inputs.add(DialogInput.singleOption(
                    key,
                    INPUT_WIDTH,
                    entries,
                    TextUtil.parse("<yellow>Answer Q" + (qIdx + 1) + "</yellow>"),
                    true
            ));
        }

        int questionCount = questions.size();
        ActionButton submitButton = ActionButton.builder(TextUtil.parse(quizContent.submitButton()))
                .tooltip(TextUtil.parse("<green>Submit your answers for verification</green>"))
                .width(BUTTON_WIDTH)
                .action(DialogAction.customClick(
                        (view, audience) -> {
                            List<Integer> chosen = new ArrayList<>(questionCount);
                            for (int i = 0; i < questionCount; i++) {
                                String rawVal = view.getText("q_" + i);
                                chosen.add(parseOptionIndex(rawVal));
                            }
                            dispatchToPlayer(uuid, () -> callbacks.onQuizSubmitted(uuid, chosen));
                        },
                        singleUseOptions()
                ))
                .build();

        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(TextUtil.parse(quizContent.title()))
                        .body(bodies)
                        .inputs(inputs)
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .build())
                .type(DialogType.notice(submitButton))
        );

        showDialogSafely(player, dialog);
    }

    @Override
    public void openRoleSelection(Player player, OnboardingSession session, GateFlowConfig config, UiCallbacks callbacks) {
        UUID uuid = player.getUniqueId();
        GateFlowConfig.RolesContent rolesContent = config.rolesContent();

        List<DialogBody> bodies = new ArrayList<>();
        bodies.add(DialogBody.plainMessage(TextUtil.parse(rolesContent.description()), BODY_WIDTH));

        List<ActionButton> roleButtons = new ArrayList<>(rolesContent.orderedRoles().size());
        for (RoleDefinition role : rolesContent.orderedRoles()) {
            String roleId = role.id();
            bodies.add(DialogBody.plainMessage(
                    TextUtil.parse(role.displayName() + " <dark_gray>—</dark_gray> <gray>" + escapeMiniMessage(role.description()) + "</gray>"),
                    BODY_WIDTH
            ));

            ActionButton button = ActionButton.builder(TextUtil.parse(role.displayName()))
                    .tooltip(TextUtil.parse("<gray>" + escapeMiniMessage(role.description()) + "</gray>"))
                    .width(ROLE_BUTTON_WIDTH)
                    .action(DialogAction.customClick(
                            (view, audience) -> dispatchToPlayer(uuid, () -> callbacks.onRoleSelected(uuid, roleId)),
                            singleUseOptions()
                    ))
                    .build();
            roleButtons.add(button);
        }

        int columns = roleButtons.size() >= 2 ? 2 : 1;

        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(TextUtil.parse(rolesContent.title()))
                        .body(bodies)
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .build())
                .type(DialogType.multiAction(roleButtons, null, columns))
        );

        showDialogSafely(player, dialog);
    }

    private void showDialogSafely(Player player, Dialog dialog) {
        player.getScheduler().run(plugin, task -> {
            if (!player.isOnline()) {
                return;
            }
            if (player.getOpenInventory().getType() != InventoryType.CRAFTING) {
                player.closeInventory();
            }
            player.showDialog(dialog);
        }, null);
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

    private List<DialogBody> buildRulesBodies(GateFlowConfig.RulesContent rules, int version) {
        List<DialogBody> bodies = new ArrayList<>(rules.entries().size() + 1);
        bodies.add(DialogBody.plainMessage(
                TextUtil.parse(rules.subtitle() + " <dark_gray>(v" + version + ")</dark_gray>"),
                BODY_WIDTH
        ));

        for (RuleEntry entry : rules.entries()) {
            Component ruleComponent = TextUtil.parse(
                    "<aqua><bold>" + escapeMiniMessage(entry.title()) + "</bold></aqua>\n"
                            + "<gray>" + escapeMiniMessage(entry.body()) + "</gray>"
            );
            bodies.add(DialogBody.plainMessage(ruleComponent, BODY_WIDTH));
        }
        return bodies;
    }

    private static ClickCallback.Options singleUseOptions() {
        return ClickCallback.Options.builder()
                .uses(1)
                .lifetime(CALLBACK_LIFETIME)
                .build();
    }

    private static int parseOptionIndex(String raw) {
        if (raw == null || raw.isBlank()) {
            return -1;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static String escapeMiniMessage(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.replace("<", "\\<");
    }
}