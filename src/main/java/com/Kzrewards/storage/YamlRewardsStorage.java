package com.kzrewards.storage;

import com.kzrewards.model.PlayerData;
import com.kzrewards.model.QueuedReward;
import com.kzrewards.model.RewardsData;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.logging.Level;

public final class YamlRewardsStorage implements RewardsStorageBackend {

    private final JavaPlugin plugin;
    private final File dataFile;

    public YamlRewardsStorage(JavaPlugin plugin, File dataFile) {
        this.plugin = plugin;
        this.dataFile = dataFile;
    }

    @Override
    public void init() {
    }

    public boolean exists() {
        return dataFile.exists();
    }

    @Override
    public RewardsData load() throws IOException, InvalidConfigurationException {
        if (!plugin.getDataFolder().exists() && !plugin.getDataFolder().mkdirs()) {
            throw new IOException("Could not create the KzRewards data folder.");
        }

        YamlConfiguration data = new YamlConfiguration();
        if (dataFile.exists()) {
            String contents = Files.readString(dataFile.toPath(), StandardCharsets.UTF_8);
            data.loadFromString(contents);
        }

        RewardsData rewardsData = new RewardsData();

        if (hasInvalidDate(data, "tracking-start-date")
                || hasInvalidDate(data, "last-processed-date")) {
            throw new InvalidConfigurationException("streak-data.yml contains an invalid tracking date.");
        }

        rewardsData.setTrackingStartDate(parseDate(data.getString("tracking-start-date")));
        rewardsData.setLastProcessedDate(parseDate(data.getString("last-processed-date")));

        ConfigurationSection dates = data.getConfigurationSection("online-dates");
        if (dates != null) {
            for (String dateText : dates.getKeys(false)) {
                LocalDate date = parseDate(dateText);
                if (date == null) {
                    throw new InvalidConfigurationException("Invalid date under online-dates: " + dateText);
                }
                if (dates.getBoolean(dateText)) {
                    rewardsData.getOnlineDates().add(date);
                }
            }
        }

        ConfigurationSection playersSection = data.getConfigurationSection("players");
        if (playersSection != null) {
            for (String uuidText : playersSection.getKeys(false)) {
                UUID uuid;
                try {
                    uuid = UUID.fromString(uuidText);
                } catch (IllegalArgumentException exception) {
                    throw new InvalidConfigurationException("Invalid player UUID in streak-data.yml: " + uuidText, exception);
                }

                ConfigurationSection playerSection = playersSection.getConfigurationSection(uuidText);
                if (playerSection == null) {
                    throw new InvalidConfigurationException("Player entry is not a section: " + uuidText);
                }

                if (hasInvalidDate(playerSection, "last-processed-date")
                        || hasInvalidDate(playerSection, "last-qualified-date")) {
                    throw new InvalidConfigurationException("Invalid saved date for player " + uuidText);
                }

                PlayerData player = new PlayerData();
                player.loadBaseFields(
                        playerSection.getString("name", ""),
                        playerSection.getInt("current-streak", 0),
                        playerSection.getInt("longest-streak", 0),
                        parseDate(playerSection.getString("last-processed-date")),
                        parseDate(playerSection.getString("last-qualified-date")),
                        playerSection.getString("pending-reward-id"),
                        playerSection.getBoolean("reward-attempted", false),
                        playerSection.getBoolean("referral-milestone-claimed", false),
                        playerSection.getInt("streak-seasonal-keys", 0),
                        playerSection.getInt("referral-seasonal-keys", 0)
                );

                Set<Integer> claimedStreak = new TreeSet<>(playerSection.getIntegerList("claimed-streak-milestones"));
                player.loadClaimedStreakMilestones(claimedStreak);

                Set<Integer> claimedReferral = new TreeSet<>(playerSection.getIntegerList("claimed-referral-milestones"));
                if (claimedReferral.isEmpty() && player.isReferralMilestoneClaimed()) {
                    int legacyReq = Math.max(1, plugin.getConfig().getInt("referrals.required-qualified-referrals", 10));
                    claimedReferral.add(legacyReq);
                }
                player.loadClaimedReferralMilestones(claimedReferral);

                ConfigurationSection queuedSection = playerSection.getConfigurationSection("queued-rewards");
                if (queuedSection != null) {
                    List<QueuedReward> queued = new ArrayList<>();
                    for (String claimId : queuedSection.getKeys(false)) {
                        ConfigurationSection entry = queuedSection.getConfigurationSection(claimId);
                        if (entry == null) {
                            continue;
                        }
                        queued.add(new QueuedReward(
                                claimId,
                                entry.getString("kind", "streak"),
                                entry.getInt("milestone", 0),
                                entry.getString("name", ""),
                                entry.getStringList("commands"),
                                entry.getString("message", ""),
                                entry.getString("broadcast", ""),
                                entry.getBoolean("count-as-seasonal-key", false),
                                entry.getLong("created-at", 0L)
                        ));
                    }
                    player.loadQueuedRewards(queued);
                }

                rewardsData.getPlayers().put(uuid, player);
            }
        }

        return rewardsData;
    }

    @Override
    public void save(RewardsData rewardsData) throws IOException {
        if (!plugin.getDataFolder().exists() && !plugin.getDataFolder().mkdirs()) {
            throw new IOException("Could not create the KzRewards data folder.");
        }

        LocalDate trackingStartDate = rewardsData.getTrackingStartDate();
        LocalDate lastProcessedDate = rewardsData.getLastProcessedDate();
        Set<LocalDate> onlineDates = Set.copyOf(rewardsData.getOnlineDates());

        Map<UUID, PlayerData.Snapshot> playerSnapshots = new HashMap<>();
        for (var entry : rewardsData.getPlayers().entrySet()) {
            playerSnapshots.put(entry.getKey(), entry.getValue().snapshot());
        }

        YamlConfiguration data = new YamlConfiguration();

        // Preserve existing unrelated YAML keys.
        if (dataFile.exists()) {
            try {
                data.loadFromString(Files.readString(dataFile.toPath(), StandardCharsets.UTF_8));
            } catch (IOException | InvalidConfigurationException exception) {
                throw new IOException("Refusing to overwrite unreadable streak-data.yml.", exception);
            }
        }

        data.set("tracking-start-date", dateString(trackingStartDate));
        data.set("last-processed-date", dateString(lastProcessedDate));

        data.set("online-dates", null);
        for (LocalDate date : onlineDates) {
            data.set("online-dates." + date, true);
        }

        for (var entry : playerSnapshots.entrySet()) {
            String path = "players." + entry.getKey();
            PlayerData.Snapshot player = entry.getValue();

            data.set(path + ".name", player.name());
            data.set(path + ".current-streak", player.currentStreak());
            data.set(path + ".longest-streak", player.longestStreak());
            data.set(path + ".last-processed-date", dateString(player.lastProcessedDate()));
            data.set(path + ".last-qualified-date", dateString(player.lastQualifiedDate()));
            data.set(path + ".pending-reward-id", player.pendingRewardId());
            data.set(path + ".reward-attempted", player.rewardAttempted());
            data.set(path + ".referral-milestone-claimed", player.referralMilestoneClaimed());
            data.set(path + ".streak-seasonal-keys", player.streakSeasonalKeys());
            data.set(path + ".referral-seasonal-keys", player.referralSeasonalKeys());
            data.set(path + ".claimed-streak-milestones", new ArrayList<>(player.claimedStreakMilestones()));
            data.set(path + ".claimed-referral-milestones", new ArrayList<>(player.claimedReferralMilestones()));

            data.set(path + ".queued-rewards", null);
            for (QueuedReward queued : player.queuedRewards()) {
                String qPath = path + ".queued-rewards." + queued.claimId();
                data.set(qPath + ".kind", queued.kind());
                data.set(qPath + ".milestone", queued.milestone());
                data.set(qPath + ".name", queued.rewardName());
                data.set(qPath + ".commands", new ArrayList<>(queued.commands()));
                data.set(qPath + ".message", queued.message());
                data.set(qPath + ".broadcast", queued.broadcast());
                data.set(qPath + ".count-as-seasonal-key", queued.countAsSeasonalKey());
                data.set(qPath + ".created-at", queued.createdAt());
            }
        }

        File temporaryFile = new File(dataFile.getPath() + ".tmp");
        boolean temporaryFileWritten = false;

        try {
            data.save(temporaryFile);
            temporaryFileWritten = true;

            try {
                Files.move(
                        temporaryFile.toPath(),
                        dataFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                );
            } catch (AtomicMoveNotSupportedException exception) {
                plugin.getLogger().warning(
                        "Atomic file replacement is not supported. Using a non-atomic replacement for streak-data.yml."
                );
                Files.move(
                        temporaryFile.toPath(),
                        dataFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                );
            }
        } catch (IOException exception) {
            if (!temporaryFileWritten) {
                try {
                    Files.deleteIfExists(temporaryFile.toPath());
                } catch (IOException cleanupException) {
                    plugin.getLogger().log(Level.WARNING, "Could not remove incomplete temporary data.", cleanupException);
                }
            }
            throw exception;
        }

        for (var entry : playerSnapshots.entrySet()) {
            PlayerData pd = rewardsData.getPlayers().get(entry.getKey());
            if (pd != null) {
                pd.markSaved(entry.getValue().version());
            }
        }
    }

    @Override
    public void close() {
    }

    private boolean hasInvalidDate(ConfigurationSection section, String key) {
        String value = section.getString(key);
        return value != null && !value.isBlank() && parseDate(value) == null;
    }

    private String dateString(LocalDate date) {
        return date == null ? null : date.toString();
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException exception) {
            return null;
        }
    }
}
