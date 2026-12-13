package com.nexusdev.gateflow.storage;

import com.nexusdev.gateflow.config.GateFlowConfig;
import com.nexusdev.gateflow.model.ClientPlatform;
import com.nexusdev.gateflow.model.PlayerOnboardingRecord;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * WAL-mode SQLite repository backed by HikariCP.
 * All runtime queries execute asynchronously on Paper/Folia's AsyncScheduler.
 */
public final class SqliteOnboardingRepository implements OnboardingRepository {

    private static final String CREATE_TABLE_SQL = """
            CREATE TABLE IF NOT EXISTS onboarding_records (
                uuid TEXT PRIMARY KEY NOT NULL,
                username TEXT NOT NULL,
                accepted_rules_version INTEGER NOT NULL DEFAULT 0,
                quiz_passed INTEGER NOT NULL DEFAULT 0,
                selected_role TEXT NULL,
                starter_claimed INTEGER NOT NULL DEFAULT 0,
                completed_at INTEGER NOT NULL DEFAULT 0,
                client_platform TEXT NOT NULL DEFAULT 'JAVA'
            );
            """;

    private static final String CREATE_USERNAME_INDEX_SQL = """
            CREATE INDEX IF NOT EXISTS idx_onboarding_username_nocase
            ON onboarding_records (username COLLATE NOCASE);
            """;

    private static final String SELECT_BY_UUID_SQL = """
            SELECT uuid, username, accepted_rules_version, quiz_passed,
                   selected_role, starter_claimed, completed_at, client_platform
            FROM onboarding_records
            WHERE uuid = ?;
            """;

    private static final String SELECT_BY_USERNAME_SQL = """
            SELECT uuid, username, accepted_rules_version, quiz_passed,
                   selected_role, starter_claimed, completed_at, client_platform
            FROM onboarding_records
            WHERE username = ? COLLATE NOCASE
            ORDER BY completed_at DESC
            LIMIT 1;
            """;

    private static final String UPSERT_SQL = """
            INSERT INTO onboarding_records (
                uuid, username, accepted_rules_version, quiz_passed,
                selected_role, starter_claimed, completed_at, client_platform
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(uuid) DO UPDATE SET
                username = excluded.username,
                accepted_rules_version = excluded.accepted_rules_version,
                quiz_passed = excluded.quiz_passed,
                selected_role = excluded.selected_role,
                starter_claimed = excluded.starter_claimed,
                completed_at = excluded.completed_at,
                client_platform = excluded.client_platform;
            """;

    private final Plugin plugin;
    private final Logger logger;
    private final GateFlowConfig.StorageSettings settings;
    private final Set<CompletableFuture<?>> inFlightTasks = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closing = new AtomicBoolean(false);

    private volatile HikariDataSource dataSource;

    public SqliteOnboardingRepository(Plugin plugin, GateFlowConfig.StorageSettings settings) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
        this.settings = settings;
    }

    @Override
    public void initialize() {
        File dbFile = new File(plugin.getDataFolder(), settings.sqliteFile());
        File parent = dbFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IllegalStateException("Failed to create SQLite storage directory: " + parent.getAbsolutePath());
        }

        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("GateFlow-SQLite");
        hikari.setDriverClassName("org.sqlite.JDBC");
        hikari.setJdbcUrl("jdbc:sqlite:" + dbFile.getAbsolutePath());
        hikari.setMaximumPoolSize(settings.poolSize());
        hikari.setMinimumIdle(1);
        hikari.setConnectionTimeout(settings.connectionTimeoutMs());
        hikari.setConnectionInitSql(
                "PRAGMA journal_mode=WAL; "
                        + "PRAGMA synchronous=NORMAL; "
                        + "PRAGMA foreign_keys=ON; "
                        + "PRAGMA busy_timeout=" + settings.busyTimeoutMs() + ";"
        );

        this.dataSource = new HikariDataSource(hikari);

        try (Connection conn = dataSource.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute(CREATE_TABLE_SQL);
            stmt.execute(CREATE_USERNAME_INDEX_SQL);
            logger.info("SQLite onboarding repository initialized in WAL mode at " + dbFile.getName());
        } catch (SQLException ex) {
            close();
            throw new IllegalStateException("Failed to initialize GateFlow SQLite schema.", ex);
        }
    }

    @Override
    public CompletableFuture<Optional<PlayerOnboardingRecord>> findByUuid(UUID uuid) {
        return supplyAsync(() -> querySingleByUuid(uuid));
    }

    @Override
    public CompletableFuture<Optional<PlayerOnboardingRecord>> findByUsername(String username) {
        return supplyAsync(() -> {
            ensureOpen();
            try (Connection conn = dataSource.getConnection();
                 PreparedStatement ps = conn.prepareStatement(SELECT_BY_USERNAME_SQL)) {
                ps.setString(1, username);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                logger.log(Level.SEVERE, "Failed to query onboarding record for username=" + username, ex);
                throw new RuntimeException(ex);
            }
        });
    }

    @Override
    public CompletableFuture<Void> upsert(PlayerOnboardingRecord record) {
        return supplyAsync(() -> {
            executeUpsert(record);
            return null;
        });
    }

    @Override
    public CompletableFuture<Optional<PlayerOnboardingRecord>> reset(UUID uuid, boolean keepStarterClaimed) {
        return supplyAsync(() -> {
            Optional<PlayerOnboardingRecord> existing = querySingleByUuid(uuid);
            if (existing.isEmpty()) {
                return Optional.empty();
            }
            PlayerOnboardingRecord resetRecord = existing.get().reset(keepStarterClaimed);
            executeUpsert(resetRecord);
            return Optional.of(resetRecord);
        });
    }

    @Override
    public void close() {
        if (!closing.compareAndSet(false, true)) {
            return;
        }
        if (!inFlightTasks.isEmpty()) {
            try {
                CompletableFuture.allOf(inFlightTasks.toArray(new CompletableFuture[0]))
                        .get(5, TimeUnit.SECONDS);
            } catch (Exception ex) {
                logger.log(Level.WARNING, "Timed out waiting for in-flight SQLite tasks during shutdown.", ex);
            }
        }
        HikariDataSource ds = this.dataSource;
        if (ds != null && !ds.isClosed()) {
            ds.close();
            logger.info("Closed GateFlow SQLite connection pool cleanly.");
        }
    }

    private Optional<PlayerOnboardingRecord> querySingleByUuid(UUID uuid) {
        ensureOpen();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(SELECT_BY_UUID_SQL)) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        } catch (SQLException ex) {
            logger.log(Level.SEVERE, "Failed to query onboarding record for uuid=" + uuid, ex);
            throw new RuntimeException(ex);
        }
    }

    private void executeUpsert(PlayerOnboardingRecord record) {
        ensureOpen();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(UPSERT_SQL)) {
            ps.setString(1, record.uuid().toString());
            ps.setString(2, record.username());
            ps.setInt(3, record.acceptedRulesVersion());
            ps.setInt(4, record.quizPassed() ? 1 : 0);
            ps.setString(5, record.selectedRole());
            ps.setInt(6, record.starterClaimed() ? 1 : 0);
            ps.setLong(7, record.completedAt());
            ps.setString(8, record.clientPlatform().name());
            ps.executeUpdate();
        } catch (SQLException ex) {
            logger.log(Level.SEVERE, "Failed to upsert onboarding record for uuid=" + record.uuid(), ex);
            throw new RuntimeException(ex);
        }
    }

    private <T> CompletableFuture<T> supplyAsync(Supplier<T> work) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (closing.get()) {
            future.completeExceptionally(new IllegalStateException("Repository is shutting down."));
            return future;
        }
        inFlightTasks.add(future);
        future.whenComplete((res, err) -> inFlightTasks.remove(future));

        Bukkit.getAsyncScheduler().runNow(plugin, task -> {
            try {
                future.complete(work.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        return future;
    }

    private void ensureOpen() {
        if (dataSource == null || dataSource.isClosed()) {
            throw new IllegalStateException("GateFlow SQLite datasource is not open.");
        }
    }

    private PlayerOnboardingRecord mapRow(ResultSet rs) throws SQLException {
        return new PlayerOnboardingRecord(
                UUID.fromString(rs.getString("uuid")),
                rs.getString("username"),
                rs.getInt("accepted_rules_version"),
                rs.getInt("quiz_passed") != 0,
                rs.getString("selected_role"),
                rs.getInt("starter_claimed") != 0,
                rs.getLong("completed_at"),
                ClientPlatform.fromDatabaseValue(rs.getString("client_platform"))
        );
    }
}