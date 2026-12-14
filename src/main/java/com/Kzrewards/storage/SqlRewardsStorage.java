package com.kzrewards.storage;

import com.kzrewards.model.PlayerData;
import com.kzrewards.model.QueuedReward;
import com.kzrewards.model.RewardsData;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

public final class SqlRewardsStorage implements RewardsStorageBackend {

    private final JavaPlugin plugin;
    private final StorageType type;
    private final String metaTable;
    private final String onlineDatesTable;
    private final String playersTable;
    private final String queuedTable;
    private HikariDataSource dataSource;

    public SqlRewardsStorage(JavaPlugin plugin, StorageType type) {
        this.plugin = plugin;
        this.type = type;

        String prefix = sanitizePrefix(
                plugin.getConfig().getString("database.table-prefix", "kzrewards_")
        );
        this.metaTable = prefix + "metadata";
        this.onlineDatesTable = prefix + "online_dates";
        this.playersTable = prefix + "players";
        this.queuedTable = prefix + "queued_rewards";
    }

    @Override
    public void init() throws Exception {
        ClassLoader previousCl = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(plugin.getClass().getClassLoader());
        try {
            HikariConfig config = createHikariConfig();
            dataSource = new HikariDataSource(config);
            createTables();
        } finally {
            Thread.currentThread().setContextClassLoader(previousCl);
        }
    }

    private HikariConfig createHikariConfig() {
        HikariConfig config = new HikariConfig();
        config.setPoolName("KzRewards-" + type.name());

        long timeoutMs = Math.max(
                1000L,
                plugin.getConfig().getLong("database.sql.connection-timeout-ms", 10000L)
        );
        config.setConnectionTimeout(timeoutMs);

        switch (type) {
            case SQLITE -> {
                String fileName = plugin.getConfig().getString("database.sqlite.file", "kzrewards.db");
                File dbFile = new File(plugin.getDataFolder(), fileName);
                File parent = dbFile.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }

                config.setDriverClassName("org.sqlite.JDBC");
                config.setJdbcUrl("jdbc:sqlite:" + dbFile.getAbsolutePath());
                config.setMaximumPoolSize(1);
                config.setConnectionInitSql(
                        "PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL; PRAGMA busy_timeout=5000;"
                );
            }
            case MYSQL -> configureRemoteSql(config, "com.mysql.cj.jdbc.Driver", "jdbc:mysql://", 3306);
            case MARIADB -> configureRemoteSql(config, "org.mariadb.jdbc.Driver", "jdbc:mariadb://", 3306);
            case POSTGRESQL -> configureRemoteSql(config, "org.postgresql.Driver", "jdbc:postgresql://", 5432);
            case CLICKHOUSE -> {
                String host = plugin.getConfig().getString("database.clickhouse.host", "127.0.0.1");
                int port = plugin.getConfig().getInt("database.clickhouse.port", 8123);
                String db = plugin.getConfig().getString("database.clickhouse.database", "kzplugins");
                boolean ssl = plugin.getConfig().getBoolean("database.clickhouse.use-ssl", false);
                int poolSize = Math.max(1, plugin.getConfig().getInt("database.clickhouse.pool-size", 4));
                long chTimeout = Math.max(
                        1000L,
                        plugin.getConfig().getLong("database.clickhouse.connection-timeout-ms", timeoutMs)
                );

                config.setConnectionTimeout(chTimeout);
                config.setDriverClassName("com.clickhouse.jdbc.ClickHouseDriver");
                config.setJdbcUrl("jdbc:clickhouse://" + host + ":" + port + "/" + db + (ssl ? "?ssl=true" : ""));
                config.setUsername(plugin.getConfig().getString("database.clickhouse.username", "default"));
                config.setPassword(plugin.getConfig().getString("database.clickhouse.password", ""));
                config.setMaximumPoolSize(poolSize);
            }
            default -> throw new IllegalStateException("Unsupported SQL storage type: " + type);
        }

        ConfigurationSection props = plugin.getConfig().getConfigurationSection("database.sql.properties");
        if (props != null && type != StorageType.SQLITE) {
            for (String key : props.getKeys(false)) {
                String value = props.getString(key);
                if (value != null) {
                    config.addDataSourceProperty(key, value);
                }
            }
        }

        return config;
    }

    private void configureRemoteSql(
            HikariConfig config,
            String driverClass,
            String scheme,
            int defaultPort
    ) {
        String host = plugin.getConfig().getString("database.sql.host", "127.0.0.1");
        int port = plugin.getConfig().getInt("database.sql.port", defaultPort);
        String database = plugin.getConfig().getString("database.sql.database", "kzplugins");
        boolean useSsl = plugin.getConfig().getBoolean("database.sql.use-ssl", false);
        int poolSize = Math.max(1, plugin.getConfig().getInt("database.sql.pool-size", 8));

        String url = scheme + host + ":" + port + "/" + database
                + (type == StorageType.POSTGRESQL
                ? (useSsl ? "?sslmode=require" : "?sslmode=disable")
                : "?useSSL=" + useSsl + "&allowPublicKeyRetrieval=true&useUnicode=true&characterEncoding=UTF-8");

        config.setDriverClassName(driverClass);
        config.setJdbcUrl(url);
        config.setUsername(plugin.getConfig().getString("database.sql.username", "root"));
        config.setPassword(plugin.getConfig().getString("database.sql.password", ""));
        config.setMaximumPoolSize(poolSize);
    }

    private void createTables() throws SQLException {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            if (type == StorageType.CLICKHOUSE) {
                stmt.execute("CREATE TABLE IF NOT EXISTS " + metaTable + " ("
                        + "meta_key String, "
                        + "meta_value Nullable(String), "
                        + "updated_at Int64"
                        + ") ENGINE = ReplacingMergeTree(updated_at) ORDER BY meta_key");
                stmt.execute("CREATE TABLE IF NOT EXISTS " + onlineDatesTable + " ("
                        + "online_date String, "
                        + "updated_at Int64"
                        + ") ENGINE = ReplacingMergeTree(updated_at) ORDER BY online_date");
                stmt.execute("CREATE TABLE IF NOT EXISTS " + playersTable + " ("
                        + "uuid String, "
                        + "name String, "
                        + "current_streak Int32, "
                        + "longest_streak Int32, "
                        + "last_processed_date Nullable(String), "
                        + "last_qualified_date Nullable(String), "
                        + "pending_reward_id Nullable(String), "
                        + "reward_attempted UInt8, "
                        + "referral_milestone_claimed UInt8, "
                        + "streak_seasonal_keys Int32, "
                        + "referral_seasonal_keys Int32, "
                        + "claimed_streak_milestones String, "
                        + "claimed_referral_milestones String, "
                        + "updated_at Int64"
                        + ") ENGINE = ReplacingMergeTree(updated_at) ORDER BY uuid");
                stmt.execute("CREATE TABLE IF NOT EXISTS " + queuedTable + " ("
                        + "claim_id String, "
                        + "uuid String, "
                        + "kind String, "
                        + "milestone Int32, "
                        + "reward_name String, "
                        + "commands String, "
                        + "message String, "
                        + "broadcast String, "
                        + "count_as_key UInt8, "
                        + "created_at Int64, "
                        + "active UInt8, "
                        + "updated_at Int64"
                        + ") ENGINE = ReplacingMergeTree(updated_at) ORDER BY (uuid, claim_id)");
            } else {
                stmt.execute("CREATE TABLE IF NOT EXISTS " + metaTable + " ("
                        + "meta_key VARCHAR(64) PRIMARY KEY, "
                        + "meta_value VARCHAR(255), "
                        + "updated_at BIGINT NOT NULL"
                        + ")");
                stmt.execute("CREATE TABLE IF NOT EXISTS " + onlineDatesTable + " ("
                        + "online_date VARCHAR(10) PRIMARY KEY, "
                        + "updated_at BIGINT NOT NULL"
                        + ")");
                stmt.execute("CREATE TABLE IF NOT EXISTS " + playersTable + " ("
                        + "uuid VARCHAR(36) PRIMARY KEY, "
                        + "name VARCHAR(64) NOT NULL, "
                        + "current_streak INT NOT NULL, "
                        + "longest_streak INT NOT NULL, "
                        + "last_processed_date VARCHAR(10), "
                        + "last_qualified_date VARCHAR(10), "
                        + "pending_reward_id VARCHAR(128), "
                        + "reward_attempted BOOLEAN NOT NULL, "
                        + "referral_milestone_claimed BOOLEAN NOT NULL, "
                        + "streak_seasonal_keys INT NOT NULL, "
                        + "referral_seasonal_keys INT NOT NULL, "
                        + "claimed_streak_milestones TEXT NOT NULL, "
                        + "claimed_referral_milestones TEXT NOT NULL, "
                        + "updated_at BIGINT NOT NULL"
                        + ")");
                stmt.execute("CREATE TABLE IF NOT EXISTS " + queuedTable + " ("
                        + "claim_id VARCHAR(128) PRIMARY KEY, "
                        + "uuid VARCHAR(36) NOT NULL, "
                        + "kind VARCHAR(16) NOT NULL, "
                        + "milestone INT NOT NULL, "
                        + "reward_name VARCHAR(128) NOT NULL, "
                        + "commands TEXT NOT NULL, "
                        + "message TEXT NOT NULL, "
                        + "broadcast TEXT NOT NULL, "
                        + "count_as_key BOOLEAN NOT NULL, "
                        + "created_at BIGINT NOT NULL"
                        + ")");
            }
        }
    }

    @Override
    public RewardsData load() throws SQLException {
        RewardsData rewardsData = new RewardsData();
        String finalModifier = type == StorageType.CLICKHOUSE ? " FINAL" : "";

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SELECT meta_key, meta_value FROM " + metaTable + finalModifier)) {
                while (rs.next()) {
                    String key = rs.getString("meta_key");
                    String value = rs.getString("meta_value");
                    if ("tracking_start_date".equals(key)) {
                        rewardsData.setTrackingStartDate(parseDate(value));
                    } else if ("last_processed_date".equals(key)) {
                        rewardsData.setLastProcessedDate(parseDate(value));
                    }
                }
            }

            try (ResultSet rs = stmt.executeQuery("SELECT online_date FROM " + onlineDatesTable + finalModifier)) {
                while (rs.next()) {
                    LocalDate date = parseDate(rs.getString("online_date"));
                    if (date != null) {
                        rewardsData.getOnlineDates().add(date);
                    }
                }
            }

            Map<UUID, List<QueuedReward>> queuedByPlayer = new HashMap<>();
            String queuedQuery = type == StorageType.CLICKHOUSE
                    ? "SELECT claim_id, uuid, kind, milestone, reward_name, commands, message, broadcast, count_as_key, created_at, active FROM "
                            + queuedTable + " FINAL"
                    : "SELECT claim_id, uuid, kind, milestone, reward_name, commands, message, broadcast, count_as_key, created_at FROM "
                            + queuedTable;

            try (ResultSet rs = stmt.executeQuery(queuedQuery)) {
                while (rs.next()) {
                    if (type == StorageType.CLICKHOUSE && rs.getInt("active") == 0) {
                        continue;
                    }
                    try {
                        UUID uuid = UUID.fromString(rs.getString("uuid"));
                        String rawCommands = rs.getString("commands");
                        List<String> commands = (rawCommands == null || rawCommands.isEmpty())
                                ? List.of()
                                : Arrays.asList(rawCommands.split("\n"));
                        queuedByPlayer.computeIfAbsent(uuid, ignored -> new ArrayList<>())
                                .add(new QueuedReward(
                                        rs.getString("claim_id"),
                                        rs.getString("kind"),
                                        rs.getInt("milestone"),
                                        rs.getString("reward_name"),
                                        commands,
                                        rs.getString("message"),
                                        rs.getString("broadcast"),
                                        rs.getInt("count_as_key") != 0,
                                        rs.getLong("created_at")
                                ));
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }

            try (ResultSet rs = stmt.executeQuery("SELECT * FROM " + playersTable + finalModifier)) {
                while (rs.next()) {
                    UUID uuid;
                    try {
                        uuid = UUID.fromString(rs.getString("uuid"));
                    } catch (IllegalArgumentException ignored) {
                        continue;
                    }

                    PlayerData player = new PlayerData();
                    player.loadBaseFields(
                            rs.getString("name"),
                            rs.getInt("current_streak"),
                            rs.getInt("longest_streak"),
                            parseDate(rs.getString("last_processed_date")),
                            parseDate(rs.getString("last_qualified_date")),
                            rs.getString("pending_reward_id"),
                            rs.getBoolean("reward_attempted"),
                            rs.getBoolean("referral_milestone_claimed"),
                            rs.getInt("streak_seasonal_keys"),
                            rs.getInt("referral_seasonal_keys")
                    );
                    player.loadClaimedStreakMilestones(parseIntSet(rs.getString("claimed_streak_milestones")));

                    Set<Integer> referralSet = parseIntSet(rs.getString("claimed_referral_milestones"));
                    if (referralSet.isEmpty() && player.isReferralMilestoneClaimed()) {
                        int legacyReq = Math.max(1, plugin.getConfig().getInt("referrals.required-qualified-referrals", 10));
                        referralSet.add(legacyReq);
                    }
                    player.loadClaimedReferralMilestones(referralSet);

                    List<QueuedReward> queued = queuedByPlayer.get(uuid);
                    if (queued != null) {
                        player.loadQueuedRewards(queued);
                    }

                    rewardsData.getPlayers().put(uuid, player);
                }
            }
        }

        return rewardsData;
    }

    @Override
    public void save(RewardsData rewardsData) throws SQLException {
        LocalDate trackingStart = rewardsData.getTrackingStartDate();
        LocalDate lastProcessed = rewardsData.getLastProcessedDate();
        Set<LocalDate> onlineDates = Set.copyOf(rewardsData.getOnlineDates());

        List<UUID> dirtyUuids = new ArrayList<>();
        List<PlayerData> dirtyPlayers = new ArrayList<>();
        List<PlayerData.Snapshot> snapshots = new ArrayList<>();

        for (var entry : rewardsData.getPlayers().entrySet()) {
            if (entry.getValue().isDirty()) {
                dirtyUuids.add(entry.getKey());
                dirtyPlayers.add(entry.getValue());
                snapshots.add(entry.getValue().snapshot());
            }
        }

        long now = System.currentTimeMillis();

        try (Connection conn = dataSource.getConnection()) {
            boolean useTransaction = type != StorageType.CLICKHOUSE;
            if (useTransaction) {
                conn.setAutoCommit(false);
            }

            try {
                upsertMeta(conn, trackingStart, lastProcessed, now);
                upsertOnlineDates(conn, onlineDates, now);

                if (!snapshots.isEmpty()) {
                    upsertPlayers(conn, dirtyUuids, snapshots, now);
                    syncQueuedRewards(conn, dirtyUuids, snapshots, now);
                }

                if (useTransaction) {
                    conn.commit();
                }
            } catch (SQLException exception) {
                if (useTransaction) {
                    try {
                        conn.rollback();
                    } catch (SQLException rollbackEx) {
                        exception.addSuppressed(rollbackEx);
                    }
                }
                throw exception;
            } finally {
                if (useTransaction) {
                    try {
                        conn.setAutoCommit(true);
                    } catch (SQLException ignored) {
                    }
                }
            }
        }

        for (int i = 0; i < dirtyPlayers.size(); i++) {
            dirtyPlayers.get(i).markSaved(snapshots.get(i).version());
        }
    }

    private void upsertMeta(Connection conn, LocalDate trackingStart, LocalDate lastProcessed, long now) throws SQLException {
        String sql = switch (type) {
            case MYSQL, MARIADB -> "INSERT INTO " + metaTable + " (meta_key, meta_value, updated_at) VALUES (?, ?, ?) "
                    + "ON DUPLICATE KEY UPDATE meta_value = VALUES(meta_value), updated_at = VALUES(updated_at)";
            case CLICKHOUSE -> "INSERT INTO " + metaTable + " (meta_key, meta_value, updated_at) VALUES (?, ?, ?)";
            default -> "INSERT INTO " + metaTable + " (meta_key, meta_value, updated_at) VALUES (?, ?, ?) "
                    + "ON CONFLICT (meta_key) DO UPDATE SET meta_value = excluded.meta_value, updated_at = excluded.updated_at";
        };

        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, "tracking_start_date");
            stmt.setString(2, trackingStart == null ? null : trackingStart.toString());
            stmt.setLong(3, now);
            stmt.addBatch();

            stmt.setString(1, "last_processed_date");
            stmt.setString(2, lastProcessed == null ? null : lastProcessed.toString());
            stmt.setLong(3, now);
            stmt.addBatch();

            stmt.executeBatch();
        }
    }

    private void upsertOnlineDates(Connection conn, Set<LocalDate> onlineDates, long now) throws SQLException {
        if (onlineDates.isEmpty()) {
            return;
        }

        String sql = switch (type) {
            case MYSQL, MARIADB -> "INSERT INTO " + onlineDatesTable + " (online_date, updated_at) VALUES (?, ?) "
                    + "ON DUPLICATE KEY UPDATE updated_at = VALUES(updated_at)";
            case CLICKHOUSE -> "INSERT INTO " + onlineDatesTable + " (online_date, updated_at) VALUES (?, ?)";
            default -> "INSERT INTO " + onlineDatesTable + " (online_date, updated_at) VALUES (?, ?) "
                    + "ON CONFLICT (online_date) DO UPDATE SET updated_at = excluded.updated_at";
        };

        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            for (LocalDate date : onlineDates) {
                stmt.setString(1, date.toString());
                stmt.setLong(2, now);
                stmt.addBatch();
            }
            stmt.executeBatch();
        }
    }

    private void upsertPlayers(
            Connection conn,
            List<UUID> uuids,
            List<PlayerData.Snapshot> snapshots,
            long now
    ) throws SQLException {
        String sql = switch (type) {
            case MYSQL, MARIADB -> "INSERT INTO " + playersTable
                    + " (uuid, name, current_streak, longest_streak, last_processed_date, last_qualified_date, "
                    + "pending_reward_id, reward_attempted, referral_milestone_claimed, streak_seasonal_keys, "
                    + "referral_seasonal_keys, claimed_streak_milestones, claimed_referral_milestones, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON DUPLICATE KEY UPDATE name = VALUES(name), current_streak = VALUES(current_streak), "
                    + "longest_streak = VALUES(longest_streak), last_processed_date = VALUES(last_processed_date), "
                    + "last_qualified_date = VALUES(last_qualified_date), pending_reward_id = VALUES(pending_reward_id), "
                    + "reward_attempted = VALUES(reward_attempted), "
                    + "referral_milestone_claimed = VALUES(referral_milestone_claimed), "
                    + "streak_seasonal_keys = VALUES(streak_seasonal_keys), "
                    + "referral_seasonal_keys = VALUES(referral_seasonal_keys), "
                    + "claimed_streak_milestones = VALUES(claimed_streak_milestones), "
                    + "claimed_referral_milestones = VALUES(claimed_referral_milestones), "
                    + "updated_at = VALUES(updated_at)";
            case CLICKHOUSE -> "INSERT INTO " + playersTable
                    + " (uuid, name, current_streak, longest_streak, last_processed_date, last_qualified_date, "
                    + "pending_reward_id, reward_attempted, referral_milestone_claimed, streak_seasonal_keys, "
                    + "referral_seasonal_keys, claimed_streak_milestones, claimed_referral_milestones, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
            default -> "INSERT INTO " + playersTable
                    + " (uuid, name, current_streak, longest_streak, last_processed_date, last_qualified_date, "
                    + "pending_reward_id, reward_attempted, referral_milestone_claimed, streak_seasonal_keys, "
                    + "referral_seasonal_keys, claimed_streak_milestones, claimed_referral_milestones, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                    + "ON CONFLICT (uuid) DO UPDATE SET name = excluded.name, current_streak = excluded.current_streak, "
                    + "longest_streak = excluded.longest_streak, last_processed_date = excluded.last_processed_date, "
                    + "last_qualified_date = excluded.last_qualified_date, pending_reward_id = excluded.pending_reward_id, "
                    + "reward_attempted = excluded.reward_attempted, "
                    + "referral_milestone_claimed = excluded.referral_milestone_claimed, "
                    + "streak_seasonal_keys = excluded.streak_seasonal_keys, "
                    + "referral_seasonal_keys = excluded.referral_seasonal_keys, "
                    + "claimed_streak_milestones = excluded.claimed_streak_milestones, "
                    + "claimed_referral_milestones = excluded.claimed_referral_milestones, "
                    + "updated_at = excluded.updated_at";
        };

        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            for (int i = 0; i < snapshots.size(); i++) {
                PlayerData.Snapshot p = snapshots.get(i);
                stmt.setString(1, uuids.get(i).toString());
                stmt.setString(2, p.name());
                stmt.setInt(3, p.currentStreak());
                stmt.setInt(4, p.longestStreak());
                stmt.setString(5, dateString(p.lastProcessedDate()));
                stmt.setString(6, dateString(p.lastQualifiedDate()));
                stmt.setString(7, p.pendingRewardId());
                if (type == StorageType.CLICKHOUSE) {
                    stmt.setInt(8, p.rewardAttempted() ? 1 : 0);
                    stmt.setInt(9, p.referralMilestoneClaimed() ? 1 : 0);
                } else {
                    stmt.setBoolean(8, p.rewardAttempted());
                    stmt.setBoolean(9, p.referralMilestoneClaimed());
                }
                stmt.setInt(10, p.streakSeasonalKeys());
                stmt.setInt(11, p.referralSeasonalKeys());
                stmt.setString(12, joinIntSet(p.claimedStreakMilestones()));
                stmt.setString(13, joinIntSet(p.claimedReferralMilestones()));
                stmt.setLong(14, now);
                stmt.addBatch();
            }
            stmt.executeBatch();
        }
    }

    private void syncQueuedRewards(
            Connection conn,
            List<UUID> uuids,
            List<PlayerData.Snapshot> snapshots,
            long now
    ) throws SQLException {
        if (type == StorageType.CLICKHOUSE) {
            // Tombstone existing active queued entries for updated players, then insert current queued items.
            for (int i = 0; i < uuids.size(); i++) {
                String uuidStr = uuids.get(i).toString();
                List<String> activeIds = new ArrayList<>();
                try (PreparedStatement q = conn.prepareStatement(
                        "SELECT claim_id FROM " + queuedTable + " FINAL WHERE uuid = ? AND active = 1")) {
                    q.setString(1, uuidStr);
                    try (ResultSet rs = q.executeQuery()) {
                        while (rs.next()) {
                            activeIds.add(rs.getString("claim_id"));
                        }
                    }
                }

                if (!activeIds.isEmpty()) {
                    try (PreparedStatement tomb = conn.prepareStatement(
                            "INSERT INTO " + queuedTable
                                    + " (claim_id, uuid, kind, milestone, reward_name, commands, message, broadcast, count_as_key, created_at, active, updated_at) "
                                    + "VALUES (?, ?, '', 0, '', '', '', '', 0, 0, 0, ?)")) {
                        for (String cid : activeIds) {
                            tomb.setString(1, cid);
                            tomb.setString(2, uuidStr);
                            tomb.setLong(3, now);
                            tomb.addBatch();
                        }
                        tomb.executeBatch();
                    }
                }

                List<QueuedReward> current = snapshots.get(i).queuedRewards();
                if (!current.isEmpty()) {
                    try (PreparedStatement ins = conn.prepareStatement(
                            "INSERT INTO " + queuedTable
                                    + " (claim_id, uuid, kind, milestone, reward_name, commands, message, broadcast, count_as_key, created_at, active, updated_at) "
                                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)")) {
                        for (QueuedReward qr : current) {
                            ins.setString(1, qr.claimId());
                            ins.setString(2, uuidStr);
                            ins.setString(3, qr.kind());
                            ins.setInt(4, qr.milestone());
                            ins.setString(5, qr.rewardName());
                            ins.setString(6, String.join("\n", qr.commands()));
                            ins.setString(7, qr.message());
                            ins.setString(8, qr.broadcast());
                            ins.setInt(9, qr.countAsSeasonalKey() ? 1 : 0);
                            ins.setLong(10, qr.createdAt());
                            ins.setLong(11, now + 1);
                            ins.addBatch();
                        }
                        ins.executeBatch();
                    }
                }
            }
            return;
        }

        try (PreparedStatement del = conn.prepareStatement("DELETE FROM " + queuedTable + " WHERE uuid = ?");
             PreparedStatement ins = conn.prepareStatement(
                     "INSERT INTO " + queuedTable
                             + " (claim_id, uuid, kind, milestone, reward_name, commands, message, broadcast, count_as_key, created_at) "
                             + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            for (int i = 0; i < uuids.size(); i++) {
                String uuidStr = uuids.get(i).toString();
                del.setString(1, uuidStr);
                del.addBatch();

                for (QueuedReward qr : snapshots.get(i).queuedRewards()) {
                    ins.setString(1, qr.claimId());
                    ins.setString(2, uuidStr);
                    ins.setString(3, qr.kind());
                    ins.setInt(4, qr.milestone());
                    ins.setString(5, qr.rewardName());
                    ins.setString(6, String.join("\n", qr.commands()));
                    ins.setString(7, qr.message());
                    ins.setString(8, qr.broadcast());
                    ins.setBoolean(9, qr.countAsSeasonalKey());
                    ins.setLong(10, qr.createdAt());
                    ins.addBatch();
                }
            }
            del.executeBatch();
            ins.executeBatch();
        }
    }

    @Override
    public void close() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
        }
    }

    private static String sanitizePrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return "kzrewards_";
        }
        String sanitized = prefix.replaceAll("[^a-zA-Z0-9_]", "");
        return sanitized.isEmpty() ? "kzrewards_" : sanitized;
    }

    private static String dateString(LocalDate date) {
        return date == null ? null : date.toString();
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static String joinIntSet(Set<Integer> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Integer value : values) {
            if (!sb.isEmpty()) {
                sb.append(',');
            }
            sb.append(value);
        }
        return sb.toString();
    }

    private static Set<Integer> parseIntSet(String raw) {
        Set<Integer> set = new TreeSet<>();
        if (raw == null || raw.isBlank()) {
            return set;
        }
        for (String part : raw.split(",")) {
            try {
                if (!part.isBlank()) {
                    set.add(Integer.parseInt(part.trim()));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return set;
    }
}
