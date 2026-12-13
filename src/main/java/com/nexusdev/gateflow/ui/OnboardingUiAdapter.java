package com.nexusdev.gateflow.ui;

import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.model.ClientPlatform;
import com.nexusdev.gateflow.model.OnboardingSession;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.UUID;

/**
 * Platform-agnostic UI rendering contract implemented by Java (Paper Dialog API)
 * and Bedrock (Floodgate Cumulus Forms).
 */
public interface OnboardingUiAdapter {

    /**
     * Callbacks invoked by a renderer when a player interacts with or dismisses a native screen.
     * Implementations guarantee thread-safe dispatch onto the player's entity scheduler.
     */
    interface UiCallbacks {

        void onRulesAccepted(UUID playerUuid);

        void onRulesDeclined(UUID playerUuid);

        void onQuizSubmitted(UUID playerUuid, List<Integer> selectedIndices);

        void onRoleSelected(UUID playerUuid, String roleId);

        void onUiDismissed(UUID playerUuid, boolean previewMode);
    }

    ClientPlatform platform();

    void openRules(Player player, OnboardingSession session, GateFlowConfig config, UiCallbacks callbacks);

    void openReadOnlyRules(Player player, GateFlowConfig config);

    void openQuiz(Player player, OnboardingSession session, GateFlowConfig config, UiCallbacks callbacks);

    void openRoleSelection(Player player, OnboardingSession session, GateFlowConfig config, UiCallbacks callbacks);
}