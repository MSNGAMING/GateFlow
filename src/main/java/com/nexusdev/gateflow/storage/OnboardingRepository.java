package com.nexusdev.gateflow.storage;

import com.nexusdev.gateflow.model.PlayerOnboardingRecord;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface OnboardingRepository {

    void initialize();

    CompletableFuture<Optional<PlayerOnboardingRecord>> findByUuid(UUID uuid);

    CompletableFuture<Optional<PlayerOnboardingRecord>> findByUsername(String username);

    CompletableFuture<Void> upsert(PlayerOnboardingRecord record);

    CompletableFuture<Optional<PlayerOnboardingRecord>> reset(UUID uuid, boolean keepStarterClaimed);

    void close();
}