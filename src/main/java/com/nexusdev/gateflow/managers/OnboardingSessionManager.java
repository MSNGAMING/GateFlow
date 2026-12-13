package com.nexusdev.gateflow.managers;

import com.nexusdev.gateflow.config.ConfigManager;
import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.model.ClientPlatform;
import com.nexusdev.gateflow.model.LocationSnapshot;
import com.nexusdev.gateflow.model.OnboardingSession;
import com.nexusdev.gateflow.model.OnboardingStage;
import com.nexusdev.gateflow.model.PlayerOnboardingRecord;
import com.nexusdev.gateflow.model.QuizQuestion;
import com.nexusdev.gateflow.model.RoleDefinition;
import com.nexusdev.gateflow.storage.OnboardingRepository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Thread-safe, UUID-keyed state machine governing onboarding progression,
 * quarantine enforcement, rules-version bump re-acceptance, and anti-dupe guards.
 */
public final class OnboardingSessionManager {

    public record JoinEvaluationResult(
            boolean requiresOnboarding,
            boolean reacceptanceOnly,
            OnboardingStage initialStage,
            PlayerOnboardingRecord record
    ) {
    }

    public record CompletionOutcome(
            boolean completed,
            boolean firstTimeCompletion,
            boolean grantStarterKit,
            boolean previewMode,
            RoleDefinition selectedRole,
            PlayerOnboardingRecord updatedRecord,
            OnboardingStage nextStage
    ) {
    }

    public record QuizEvaluationOutcome(
            Status status,
            int correctCount,
            int totalQuestions,
            int remainingAttempts,
            long cooldownSeconds,
            CompletionOutcome completionOutcome
    ) {
        public enum Status {
            PASSED,
            RETRY,
            COOLDOWN_TO_RULES,
            KICK,
            ON_COOLDOWN,
            PREVIEW_PASSED
        }
    }

    public record DismissalOutcome(
            boolean shouldKick,
            int dismissCount,
            int maxDismissals
    ) {
    }

    public record OnlinePlayerSnapshot(
            UUID uuid,
            String username,
            ClientPlatform platform,
            LocationSnapshot location,
            boolean hasBypass
    ) {
    }

    private final ConfigManager configManager;
    private final OnboardingRepository repository;
    private final Logger logger;

    private final ConcurrentHashMap<UUID, PlayerOnboardingRecord> recordCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, OnboardingSession> activeSessions = new ConcurrentHashMap<>();
    private final Set<UUID> loadingUuids = ConcurrentHashMap.newKeySet();

    public OnboardingSessionManager(ConfigManager configManager, OnboardingRepository repository, Logger logger) {
        this.configManager = configManager;
        this.repository = repository;
        this.logger = logger;
    }

    /**
     * Marks a player as loading and initiates an async SQLite preload (safe for AsyncPlayerPreLoginEvent).
     */
    public CompletableFuture<Optional<PlayerOnboardingRecord>> preloadRecordAsync(UUID uuid) {
        loadingUuids.add(uuid);
        return repository.findByUuid(uuid).whenComplete((optRecord, err) -> {
            if (err != null) {
                logger.log(Level.SEVERE, "Error preloading onboarding record for " + uuid, err);
                return;
            }
            optRecord.ifPresent(record -> recordCache.put(uuid, record));
        });
    }

    /**
     * Evaluates a joining player's onboarding state. Guarantees zero race windows by
     * keeping the UUID quarantined while async DB lookup finishes if not already cached.
     */
    public CompletableFuture<JoinEvaluationResult> evaluateJoin(
            UUID uuid,
            String username,
            ClientPlatform platform,
            LocationSnapshot joinLocation,
            boolean hasBypass
    ) {
        if (hasBypass) {
            loadingUuids.remove(uuid);
            activeSessions.remove(uuid);
            PlayerOnboardingRecord cached = recordCache.getOrDefault(
                    uuid,
                    PlayerOnboardingRecord.createNew(uuid, username, platform)
            );
            return CompletableFuture.completedFuture(
                    new JoinEvaluationResult(false, false, OnboardingStage.COMPLETED, cached)
            );
        }

        loadingUuids.add(uuid);
        PlayerOnboardingRecord cached = recordCache.get(uuid);
        CompletableFuture<PlayerOnboardingRecord> recordFuture;

        if (cached != null) {
            recordFuture = CompletableFuture.completedFuture(cached.withIdentity(username, platform));
        } else {
            recordFuture = repository.findByUuid(uuid)
                    .thenApply(opt -> opt
                            .map(existing -> existing.withIdentity(username, platform))
                            .orElseGet(() -> PlayerOnboardingRecord.createNew(uuid, username, platform)));
        }

        return recordFuture.thenApply(record -> {
            recordCache.put(uuid, record);
            GateFlowConfig cfg = configManager.get();

            OnboardingStage requiredStage = determineInitialStage(record, cfg);
            if (requiredStage == OnboardingStage.COMPLETED) {
                activeSessions.remove(uuid);
                loadingUuids.remove(uuid);
                return new JoinEvaluationResult(false, false, OnboardingStage.COMPLETED, record);
            }

            boolean reacceptanceOnly = record.isReturningPlayer();
            OnboardingSession session = new OnboardingSession(
                    uuid,
                    username,
                    platform,
                    requiredStage,
                    joinLocation,
                    false,
                    reacceptanceOnly
            );
            if (requiredStage == OnboardingStage.QUIZ) {
                session.setActiveQuiz(generateRandomizedQuiz(cfg));
            }
            activeSessions.put(uuid, session);
            loadingUuids.remove(uuid);
            return new JoinEvaluationResult(true, reacceptanceOnly, requiredStage, record);
        }).exceptionally(ex -> {
            logger.log(Level.SEVERE, "Failed to evaluate join state for " + username + " (" + uuid + "); enforcing quarantine fallback.", ex);
            PlayerOnboardingRecord fallback = PlayerOnboardingRecord.createNew(uuid, username, platform);
            OnboardingSession session = new OnboardingSession(
                    uuid,
                    username,
                    platform,
                    OnboardingStage.RULES,
                    joinLocation,
                    false,
                    false
            );
            activeSessions.put(uuid, session);
            loadingUuids.remove(uuid);
            return new JoinEvaluationResult(true, false, OnboardingStage.RULES, fallback);
        });
    }

    public boolean isQuarantined(UUID uuid) {
        if (loadingUuids.contains(uuid)) {
            return true;
        }
        OnboardingSession session = activeSessions.get(uuid);
        return session != null && !session.isPreviewMode() && session.stage() != OnboardingStage.COMPLETED;
    }

    public Optional<OnboardingSession> getActiveSession(UUID uuid) {
        return Optional.ofNullable(activeSessions.get(uuid));
    }

    public Optional<PlayerOnboardingRecord> getCachedRecord(UUID uuid) {
        return Optional.ofNullable(recordCache.get(uuid));
    }

    public CompletableFuture<Optional<PlayerOnboardingRecord>> lookupRecord(UUID uuid) {
        PlayerOnboardingRecord cached = recordCache.get(uuid);
        if (cached != null) {
            return CompletableFuture.completedFuture(Optional.of(cached));
        }
        return repository.findByUuid(uuid);
    }

    public CompletableFuture<Optional<PlayerOnboardingRecord>> lookupRecordByName(String username) {
        for (PlayerOnboardingRecord record : recordCache.values()) {
            if (record.username().equalsIgnoreCase(username)) {
                return CompletableFuture.completedFuture(Optional.of(record));
            }
        }
        return repository.findByUsername(username);
    }

    /**
     * Starts a non-mutating admin preview session for `/gate admin test <stage>`.
     */
    public OnboardingSession startPreviewSession(
            UUID uuid,
            String username,
            ClientPlatform platform,
            OnboardingStage stage,
            LocationSnapshot location
    ) {
        if (stage == OnboardingStage.LOADING || stage == OnboardingStage.COMPLETED) {
            throw new IllegalArgumentException("Cannot preview stage: " + stage);
        }
        OnboardingSession session = new OnboardingSession(uuid, username, platform, stage, location, true, false);
        if (stage == OnboardingStage.QUIZ) {
            session.setActiveQuiz(generateRandomizedQuiz(configManager.get()));
        }
        activeSessions.put(uuid, session);
        return session;
    }

    /**
     * Handles Stage 1 (Rules Acceptance). Advances to Quiz, Role Selection, or Immediate Completion.
     * Enforces the returning-player invariant: never allows starter kit re-claiming after a rules bump.
     */
    public CompletionOutcome handleRulesAccepted(UUID uuid) {
        OnboardingSession session = activeSessions.get(uuid);
        if (session == null) {
            throw new IllegalStateException("No active onboarding session for UUID " + uuid);
        }
        if (session.isPreviewMode()) {
            activeSessions.remove(uuid);
            return new CompletionOutcome(true, false, false, true, null, recordCache.get(uuid), OnboardingStage.COMPLETED);
        }

        GateFlowConfig cfg = configManager.get();
        PlayerOnboardingRecord current = recordCache.computeIfAbsent(
                uuid,
                id -> PlayerOnboardingRecord.createNew(id, session.username(), session.platform())
        );

        long now = System.currentTimeMillis();
        long remainingCooldown = session.remainingCooldownSeconds(now);
        boolean needsQuiz = cfg.quizEnabled() && (!current.quizPassed() || (session.isReacceptanceOnly() && cfg.reacceptRequiresQuiz()));

        if (needsQuiz && remainingCooldown > 0L) {
            return new CompletionOutcome(false, false, false, false, null, current, OnboardingStage.RULES);
        }

        PlayerOnboardingRecord updated = current.withAcceptedRules(cfg.rulesVersion());
        recordCache.put(uuid, updated);

        if (needsQuiz) {
            session.setActiveQuiz(generateRandomizedQuiz(cfg));
            session.setStage(OnboardingStage.QUIZ);
            repository.upsert(updated);
            return new CompletionOutcome(false, false, false, false, null, updated, OnboardingStage.QUIZ);
        }

        boolean needsRole = cfg.rolePickerEnabled() && !updated.starterClaimed() && (updated.selectedRole() == null || updated.selectedRole().isBlank());
        if (needsRole) {
            session.setStage(OnboardingStage.ROLE_SELECTION);
            repository.upsert(updated);
            return new CompletionOutcome(false, false, false, false, null, updated, OnboardingStage.ROLE_SELECTION);
        }

        return finalizeOnboarding(session, updated, null);
    }

    /**
     * Evaluates Stage 2 (Randomized Rules Quiz) answers against the session's shuffled question state.
     */
    public QuizEvaluationOutcome handleQuizSubmission(UUID uuid, List<Integer> chosenIndices) {
        OnboardingSession session = activeSessions.get(uuid);
        if (session == null) {
            throw new IllegalStateException("No active onboarding session for UUID " + uuid);
        }

        GateFlowConfig cfg = configManager.get();
        long now = System.currentTimeMillis();
        long activeCooldown = session.remainingCooldownSeconds(now);
        if (!session.isPreviewMode() && activeCooldown > 0L) {
            return new QuizEvaluationOutcome(
                    QuizEvaluationOutcome.Status.ON_COOLDOWN,
                    0,
                    session.activeQuiz().size(),
                    Math.max(0, cfg.quizSettings().maxAttempts() - session.quizAttempts()),
                    activeCooldown,
                    null
            );
        }

        List<OnboardingSession.PreparedQuizQuestion> questions = session.activeQuiz();
        int total = questions.size();
        int correct = 0;
        for (int i = 0; i < total; i++) {
            int submitted = (chosenIndices != null && i < chosenIndices.size()) ? chosenIndices.get(i) : -1;
            if (submitted == questions.get(i).correctPresentedIndex()) {
                correct++;
            }
        }

        if (correct == total && total > 0) {
            if (session.isPreviewMode()) {
                activeSessions.remove(uuid);
                return new QuizEvaluationOutcome(QuizEvaluationOutcome.Status.PREVIEW_PASSED, correct, total, 0, 0L, null);
            }

            PlayerOnboardingRecord current = recordCache.computeIfAbsent(
                    uuid,
                    id -> PlayerOnboardingRecord.createNew(id, session.username(), session.platform())
            );
            PlayerOnboardingRecord updated = current
                    .withAcceptedRules(cfg.rulesVersion())
                    .withQuizPassed(true);
            recordCache.put(uuid, updated);

            boolean needsRole = cfg.rolePickerEnabled() && !updated.starterClaimed()
                    && (updated.selectedRole() == null || updated.selectedRole().isBlank());
            if (needsRole) {
                session.setStage(OnboardingStage.ROLE_SELECTION);
                repository.upsert(updated);
                CompletionOutcome nextStage = new CompletionOutcome(false, false, false, false, null, updated, OnboardingStage.ROLE_SELECTION);
                return new QuizEvaluationOutcome(QuizEvaluationOutcome.Status.PASSED, correct, total, 0, 0L, nextStage);
            }

            CompletionOutcome done = finalizeOnboarding(session, updated, null);
            return new QuizEvaluationOutcome(QuizEvaluationOutcome.Status.PASSED, correct, total, 0, 0L, done);
        }

        if (session.isPreviewMode()) {
            session.setActiveQuiz(generateRandomizedQuiz(cfg));
            return new QuizEvaluationOutcome(QuizEvaluationOutcome.Status.RETRY, correct, total, 1, 0L, null);
        }

        int attempts = session.incrementQuizAttempts();
        int maxAttempts = cfg.quizSettings().maxAttempts();
        int remaining = Math.max(0, maxAttempts - attempts);

        if (attempts >= maxAttempts) {
            if (cfg.quizSettings().failAction() == GateFlowConfig.QuizFailAction.KICK) {
                return new QuizEvaluationOutcome(QuizEvaluationOutcome.Status.KICK, correct, total, 0, 0L, null);
            }
            long cooldownSec = cfg.quizSettings().cooldownSeconds();
            session.setQuizCooldownUntilMillis(now + (cooldownSec * 1000L));
            session.resetQuizAttempts();
            session.setStage(OnboardingStage.RULES);
            return new QuizEvaluationOutcome(QuizEvaluationOutcome.Status.COOLDOWN_TO_RULES, correct, total, 0, cooldownSec, null);
        }

        session.setActiveQuiz(generateRandomizedQuiz(cfg));
        return new QuizEvaluationOutcome(QuizEvaluationOutcome.Status.RETRY, correct, total, remaining, 0L, null);
    }

    /**
     * Handles Stage 3 (Role / Playstyle / Starter Kit Selection).
     * Strictly prevents kit duplication if `starterClaimed` is already true.
     */
    public CompletionOutcome handleRoleSelected(UUID uuid, String roleId) {
        OnboardingSession session = activeSessions.get(uuid);
        if (session == null) {
            throw new IllegalStateException("No active onboarding session for UUID " + uuid);
        }

        GateFlowConfig cfg = configManager.get();
        RoleDefinition role = cfg.rolesContent().findRole(roleId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown GateFlow role id: " + roleId));

        if (session.isPreviewMode()) {
            activeSessions.remove(uuid);
            return new CompletionOutcome(true, false, false, true, role, recordCache.get(uuid), OnboardingStage.COMPLETED);
        }

        PlayerOnboardingRecord current = recordCache.computeIfAbsent(
                uuid,
                id -> PlayerOnboardingRecord.createNew(id, session.username(), session.platform())
        );

        return finalizeOnboarding(session, current, role);
    }

    /**
     * Tracks UI close/escape dismissals and determines whether the player exceeded max-dismissals.
     */
    public DismissalOutcome recordDismissal(UUID uuid) {
        OnboardingSession session = activeSessions.get(uuid);
        if (session == null || session.isPreviewMode()) {
            return new DismissalOutcome(false, 0, 0);
        }
        GateFlowConfig.ClientSettings clients = configManager.get().clientSettings();
        int maxDismissals = session.platform() == ClientPlatform.BEDROCK
                ? clients.bedrockMaxDismissals()
                : clients.javaMaxDismissals();

        int count = session.incrementDismissCount();
        boolean shouldKick = maxDismissals > 0 && count >= maxDismissals;
        return new DismissalOutcome(shouldKick, count, maxDismissals);
    }

    /**
     * Applies a live rules-version bump across online players without mutating starterClaimed.
     * Returns the list of UUIDs that were transitioned into re-acceptance quarantine.
     */
    public List<UUID> applyRulesVersionBump(int newVersion, Collection<OnlinePlayerSnapshot> onlinePlayers) {
        List<UUID> prompted = new ArrayList<>();
        for (OnlinePlayerSnapshot snapshot : onlinePlayers) {
            if (snapshot.hasBypass()) {
                continue;
            }
            PlayerOnboardingRecord record = recordCache.computeIfAbsent(
                    snapshot.uuid(),
                    id -> PlayerOnboardingRecord.createNew(id, snapshot.username(), snapshot.platform())
            );
            if (record.hasAcceptedRules(newVersion)) {
                continue;
            }
            OnboardingSession existing = activeSessions.get(snapshot.uuid());
            if (existing != null && !existing.isPreviewMode() && existing.stage() != OnboardingStage.COMPLETED) {
                existing.setStage(OnboardingStage.RULES);
            } else {
                OnboardingSession session = new OnboardingSession(
                        snapshot.uuid(),
                        snapshot.username(),
                        snapshot.platform(),
                        OnboardingStage.RULES,
                        snapshot.location(),
                        false,
                        record.isReturningPlayer()
                );
                activeSessions.put(snapshot.uuid(), session);
            }
            prompted.add(snapshot.uuid());
        }
        return prompted;
    }

    /**
     * Resets a player's verification in cache and SQLite. If keepStarterClaimed is true,
     * preserves starterClaimed and selectedRole so they cannot dupe starter items.
     */
    public CompletableFuture<Optional<PlayerOnboardingRecord>> resetPlayer(UUID uuid, boolean keepStarterClaimed) {
        activeSessions.remove(uuid);
        return repository.reset(uuid, keepStarterClaimed).thenApply(optReset -> {
            optReset.ifPresent(updated -> recordCache.put(uuid, updated));
            return optReset;
        });
    }

    /**
     * Removes in-memory player state on PlayerQuitEvent to prevent leaks.
     */
    public void cleanupPlayer(UUID uuid) {
        loadingUuids.remove(uuid);
        activeSessions.remove(uuid);
        recordCache.remove(uuid);
    }

    public void shutdown() {
        loadingUuids.clear();
        activeSessions.clear();
        recordCache.clear();
    }

    private CompletionOutcome finalizeOnboarding(
            OnboardingSession session,
            PlayerOnboardingRecord current,
            RoleDefinition chosenRole
    ) {
        GateFlowConfig cfg = configManager.get();
        boolean firstTimeCompletion = !current.isReturningPlayer();
        boolean canGrantKit = chosenRole != null && !current.starterClaimed();
        String finalRoleId = chosenRole != null ? chosenRole.id() : current.selectedRole();
        boolean finalStarterClaimed = current.starterClaimed() || canGrantKit;
        long completedAt = current.completedAt() > 0L ? current.completedAt() : System.currentTimeMillis();

        PlayerOnboardingRecord finalized = current
                .withAcceptedRules(cfg.rulesVersion())
                .withCompleted(finalRoleId, finalStarterClaimed, completedAt);

        recordCache.put(session.playerUuid(), finalized);
        session.setStage(OnboardingStage.COMPLETED);
        activeSessions.remove(session.playerUuid());

        repository.upsert(finalized).exceptionally(ex -> {
            logger.log(Level.SEVERE, "Failed to persist completed onboarding record for " + session.playerUuid(), ex);
            return null;
        });

        return new CompletionOutcome(
                true,
                firstTimeCompletion,
                canGrantKit,
                false,
                chosenRole,
                finalized,
                OnboardingStage.COMPLETED
        );
    }

    private OnboardingStage determineInitialStage(PlayerOnboardingRecord record, GateFlowConfig cfg) {
        if (!record.hasAcceptedRules(cfg.rulesVersion())) {
            return OnboardingStage.RULES;
        }
        if (cfg.quizEnabled() && !record.quizPassed()) {
            return OnboardingStage.QUIZ;
        }
        if (cfg.rolePickerEnabled() && !record.starterClaimed() && (record.selectedRole() == null || record.selectedRole().isBlank())) {
            return OnboardingStage.ROLE_SELECTION;
        }
        return OnboardingStage.COMPLETED;
    }

    private List<OnboardingSession.PreparedQuizQuestion> generateRandomizedQuiz(GateFlowConfig cfg) {
        List<QuizQuestion> pool = new ArrayList<>(cfg.quizContent().pool());
        Collections.shuffle(pool, ThreadLocalRandom.current());
        int count = Math.min(cfg.quizSettings().questionCount(), pool.size());

        List<OnboardingSession.PreparedQuizQuestion> prepared = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            QuizQuestion q = pool.get(i);
            List<Integer> order = new ArrayList<>(q.options().size());
            for (int idx = 0; idx < q.options().size(); idx++) {
                order.add(idx);
            }
            if (cfg.quizSettings().shuffleOptions()) {
                Collections.shuffle(order, ThreadLocalRandom.current());
            }

            List<String> shuffledOptions = new ArrayList<>(order.size());
            int newCorrectIndex = 0;
            for (int newIdx = 0; newIdx < order.size(); newIdx++) {
                int originalIdx = order.get(newIdx);
                shuffledOptions.add(q.options().get(originalIdx));
                if (originalIdx == q.correctIndex()) {
                    newCorrectIndex = newIdx;
                }
            }
            prepared.add(new OnboardingSession.PreparedQuizQuestion(q, shuffledOptions, newCorrectIndex));
        }
        return prepared;
    }
}