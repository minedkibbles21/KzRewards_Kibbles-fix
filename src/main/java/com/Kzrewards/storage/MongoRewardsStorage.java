package com.kzrewards.storage;

import com.kzrewards.model.PlayerData;
import com.kzrewards.model.QueuedReward;
import com.kzrewards.model.RewardsData;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.ReplaceOneModel;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.WriteModel;
import org.bson.Document;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

public final class MongoRewardsStorage implements RewardsStorageBackend {

    private final JavaPlugin plugin;
    private final String metaCollectionName;
    private final String playersCollectionName;
    private MongoClient client;
    private MongoCollection<Document> metaCollection;
    private MongoCollection<Document> playersCollection;

    public MongoRewardsStorage(JavaPlugin plugin) {
        this.plugin = plugin;
        String prefix = plugin.getConfig().getString("database.mongodb.collection-prefix", "kzrewards_");
        if (prefix == null) {
            prefix = "kzrewards_";
        }
        this.metaCollectionName = prefix + "metadata";
        this.playersCollectionName = prefix + "players";
    }

    @Override
    public void init() {
        ClassLoader previousCl = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(plugin.getClass().getClassLoader());
        try {
            String uri = buildUri();
            String databaseName = plugin.getConfig().getString("database.mongodb.database", "kzplugins");
            client = MongoClients.create(uri);
            MongoDatabase database = client.getDatabase(databaseName);
            metaCollection = database.getCollection(metaCollectionName);
            playersCollection = database.getCollection(playersCollectionName);
        } finally {
            Thread.currentThread().setContextClassLoader(previousCl);
        }
    }

    private String buildUri() {
        String configuredUri = plugin.getConfig().getString("database.mongodb.uri", "");
        if (configuredUri != null && !configuredUri.isBlank()) {
            return configuredUri.trim();
        }

        String host = plugin.getConfig().getString("database.mongodb.host", "127.0.0.1");
        int port = plugin.getConfig().getInt("database.mongodb.port", 27017);
        String username = plugin.getConfig().getString("database.mongodb.username", "");
        String password = plugin.getConfig().getString("database.mongodb.password", "");
        String authSource = plugin.getConfig().getString("database.mongodb.auth-source", "admin");

        if (username != null && !username.isBlank()) {
            String encodedUser = URLEncoder.encode(username, StandardCharsets.UTF_8);
            String encodedPass = URLEncoder.encode(password == null ? "" : password, StandardCharsets.UTF_8);
            return "mongodb://" + encodedUser + ":" + encodedPass
                    + "@" + host + ":" + port + "/?authSource="
                    + URLEncoder.encode(authSource, StandardCharsets.UTF_8);
        }

        return "mongodb://" + host + ":" + port;
    }

    @Override
    public RewardsData load() {
        RewardsData rewardsData = new RewardsData();

        Document metaDoc = metaCollection.find(Filters.eq("_id", "global")).first();
        if (metaDoc != null) {
            rewardsData.setTrackingStartDate(parseDate(metaDoc.getString("tracking_start_date")));
            rewardsData.setLastProcessedDate(parseDate(metaDoc.getString("last_processed_date")));

            List<String> dates = metaDoc.getList("online_dates", String.class);
            if (dates != null) {
                for (String d : dates) {
                    LocalDate parsed = parseDate(d);
                    if (parsed != null) {
                        rewardsData.getOnlineDates().add(parsed);
                    }
                }
            }
        }

        for (Document doc : playersCollection.find()) {
            String id = doc.getString("_id");
            if (id == null) {
                continue;
            }

            UUID uuid;
            try {
                uuid = UUID.fromString(id);
            } catch (IllegalArgumentException exception) {
                continue;
            }

            PlayerData player = new PlayerData();
            player.loadBaseFields(
                    doc.getString("name"),
                    doc.getInteger("current_streak", 0),
                    doc.getInteger("longest_streak", 0),
                    parseDate(doc.getString("last_processed_date")),
                    parseDate(doc.getString("last_qualified_date")),
                    doc.getString("pending_reward_id"),
                    Boolean.TRUE.equals(doc.getBoolean("reward_attempted")),
                    Boolean.TRUE.equals(doc.getBoolean("referral_milestone_claimed")),
                    doc.getInteger("streak_seasonal_keys", 0),
                    doc.getInteger("referral_seasonal_keys", 0)
            );

            List<Integer> streakMilestones = doc.getList("claimed_streak_milestones", Integer.class);
            if (streakMilestones != null) {
                player.loadClaimedStreakMilestones(new TreeSet<>(streakMilestones));
            }

            List<Integer> referralMilestones = doc.getList("claimed_referral_milestones", Integer.class);
            Set<Integer> referralSet = referralMilestones == null ? new TreeSet<>() : new TreeSet<>(referralMilestones);
            if (referralSet.isEmpty() && player.isReferralMilestoneClaimed()) {
                int legacyReq = Math.max(1, plugin.getConfig().getInt("referrals.required-qualified-referrals", 10));
                referralSet.add(legacyReq);
            }
            player.loadClaimedReferralMilestones(referralSet);

            List<Document> queuedDocs = doc.getList("queued_rewards", Document.class);
            if (queuedDocs != null) {
                List<QueuedReward> queued = new ArrayList<>();
                for (Document qDoc : queuedDocs) {
                    List<String> cmds = qDoc.getList("commands", String.class);
                    queued.add(new QueuedReward(
                            qDoc.getString("claim_id"),
                            qDoc.getString("kind"),
                            qDoc.getInteger("milestone", 0),
                            qDoc.getString("reward_name"),
                            cmds == null ? List.of() : cmds,
                            qDoc.getString("message"),
                            qDoc.getString("broadcast"),
                            Boolean.TRUE.equals(qDoc.getBoolean("count_as_key")),
                            qDoc.getLong("created_at") == null ? 0L : qDoc.getLong("created_at")
                    ));
                }
                player.loadQueuedRewards(queued);
            }

            rewardsData.getPlayers().put(uuid, player);
        }

        return rewardsData;
    }

    @Override
    public void save(RewardsData rewardsData) {
        ReplaceOptions upsert = new ReplaceOptions().upsert(true);

        List<String> onlineDates = new ArrayList<>();
        for (LocalDate date : Set.copyOf(rewardsData.getOnlineDates())) {
            onlineDates.add(date.toString());
        }

        Document metaDoc = new Document("_id", "global")
                .append("tracking_start_date", dateString(rewardsData.getTrackingStartDate()))
                .append("last_processed_date", dateString(rewardsData.getLastProcessedDate()))
                .append("online_dates", onlineDates)
                .append("updated_at", System.currentTimeMillis());

        metaCollection.replaceOne(Filters.eq("_id", "global"), metaDoc, upsert);

        List<PlayerData> dirtyPlayers = new ArrayList<>();
        List<PlayerData.Snapshot> snapshots = new ArrayList<>();
        List<WriteModel<Document>> writes = new ArrayList<>();
        long now = System.currentTimeMillis();

        for (var entry : rewardsData.getPlayers().entrySet()) {
            if (!entry.getValue().isDirty()) {
                continue;
            }

            PlayerData.Snapshot snapshot = entry.getValue().snapshot();
            dirtyPlayers.add(entry.getValue());
            snapshots.add(snapshot);

            List<Document> queuedDocs = new ArrayList<>(snapshot.queuedRewards().size());
            for (QueuedReward qr : snapshot.queuedRewards()) {
                queuedDocs.add(new Document("claim_id", qr.claimId())
                        .append("kind", qr.kind())
                        .append("milestone", qr.milestone())
                        .append("reward_name", qr.rewardName())
                        .append("commands", new ArrayList<>(qr.commands()))
                        .append("message", qr.message())
                        .append("broadcast", qr.broadcast())
                        .append("count_as_key", qr.countAsSeasonalKey())
                        .append("created_at", qr.createdAt()));
            }

            String uuidStr = entry.getKey().toString();
            Document doc = new Document("_id", uuidStr)
                    .append("name", snapshot.name())
                    .append("current_streak", snapshot.currentStreak())
                    .append("longest_streak", snapshot.longestStreak())
                    .append("last_processed_date", dateString(snapshot.lastProcessedDate()))
                    .append("last_qualified_date", dateString(snapshot.lastQualifiedDate()))
                    .append("pending_reward_id", snapshot.pendingRewardId())
                    .append("reward_attempted", snapshot.rewardAttempted())
                    .append("referral_milestone_claimed", snapshot.referralMilestoneClaimed())
                    .append("streak_seasonal_keys", snapshot.streakSeasonalKeys())
                    .append("referral_seasonal_keys", snapshot.referralSeasonalKeys())
                    .append("claimed_streak_milestones", new ArrayList<>(snapshot.claimedStreakMilestones()))
                    .append("claimed_referral_milestones", new ArrayList<>(snapshot.claimedReferralMilestones()))
                    .append("queued_rewards", queuedDocs)
                    .append("updated_at", now);

            writes.add(new ReplaceOneModel<>(Filters.eq("_id", uuidStr), doc, upsert));
        }

        if (!writes.isEmpty()) {
            playersCollection.bulkWrite(writes);
            for (int i = 0; i < dirtyPlayers.size(); i++) {
                dirtyPlayers.get(i).markSaved(snapshots.get(i).version());
            }
        }
    }

    @Override
    public void close() {
        if (client != null) {
            client.close();
            client = null;
        }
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
}
