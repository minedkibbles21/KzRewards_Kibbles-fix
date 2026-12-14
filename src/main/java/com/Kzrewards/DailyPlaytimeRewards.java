
package com.kzrewards;

import com.kzdaily.KzDailyAPI;
import com.kzdaily.KzDailyPlugin;
import com.kzrewards.config.RewardConfig;
import com.kzrewards.model.PlayerData;
import com.kzrewards.model.RewardDefinition;
import com.kzrewards.model.RewardsData;
import com.kzrewards.rewards.RewardService;
import com.kzrewards.rewards.StreakProcessor;
import com.kzrewards.storage.RewardsStorage;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

public final class DailyPlaytimeRewards {

    private final JavaPlugin plugin;
    private final RewardsStorage storage;
    private final RewardsData rewardsData;
    private final RewardService rewardService;

    private final Map<UUID, PlayerData> players;
    private final Set<LocalDate> onlineDates;
    private final ReentrantLock processingLock = new ReentrantLock();

    private volatile StreakProcessor streakProcessor;
    private volatile KzDailyAPI dailyAPI;
    private volatile ZoneId zone;
    private volatile ScheduledTask processingTask;
    private volatile boolean dataLoaded;
    private volatile RewardConfig rewardConfig;

    private volatile boolean enabled;

    public DailyPlaytimeRewards(JavaPlugin plugin) {
        this.plugin = plugin;
        this.storage = new RewardsStorage(plugin);
        this.rewardsData = new RewardsData();

        this.players = rewardsData.getPlayers();
        this.onlineDates = rewardsData.getOnlineDates();

        this.rewardService = new RewardService(
                plugin,
                storage,
                rewardsData,
                this::isRunning
        );
    }

    public void start() {
        if (!loadData()) {
    plugin.getLogger().severe(
            "Streak data could not be loaded. "
                    + "KzRewards will not start to protect saved progress."
    );
    return;
}

dataLoaded = true;

        Plugin dependency = plugin.getServer()
                .getPluginManager()
                .getPlugin("KzDaily");

        if (!(dependency instanceof KzDailyPlugin dailyPlugin)
                || dailyPlugin.getApi() == null) {
            plugin.getLogger().severe(
                    "KzDaily API is unavailable. Streaks are disabled."
            );
            return;
        }

        dailyAPI = dailyPlugin.getApi();
        zone = dailyAPI.getTimezone();

        if (zone == null) {
            plugin.getLogger().severe(
                    "KzDaily returned no timezone. Streaks are disabled."
            );
            return;
        }

        rewardConfig = RewardConfig.load(plugin);

        streakProcessor = new StreakProcessor(
                plugin,
                dailyAPI,
                rewardsData,
                storage,
                rewardService,
                this::getRewardConfig,
                this::isRunning
        );

        LocalDate today = LocalDate.now(zone);

        if (rewardsData.getTrackingStartDate() == null) {
            rewardsData.setTrackingStartDate(today);
        }

        // Record that the server has been online today.
        onlineDates.add(today);

        // Do not start processing if the initial state cannot be saved.
        if (!saveData()) {
            plugin.getLogger().severe(
                    "Could not save initial streak data. "
                            + "Streak processing is disabled."
            );
            return;
        }

        enabled = true;

        // Process completed dates asynchronously.
        processingTask = plugin.getServer()
                .getAsyncScheduler()
                .runAtFixedRate(
                        plugin,
                        task -> runScheduledProcessing(),
                        60L,
                        60L,
                        TimeUnit.SECONDS
                );

        plugin.getLogger().info(
                "Login streaks enabled. Daily requirement: "
                        + dailyAPI.getRequiredDailySeconds()
                        + " seconds; cycle target: "
                        + getRewardTarget() + " days ("
                        + rewardConfig.getStreakRewards().size() + " milestone(s)); storage: "
                        + storage.getStorageType() + "."
        );
    }

    private void runScheduledProcessing() {
        if (!enabled || !plugin.isEnabled()) {
            return;
        }

        if (!processingLock.tryLock()) {
            return;
        }

        try {
            if (!enabled || !plugin.isEnabled()) {
                return;
            }

            LocalDate currentDate = LocalDate.now(zone);
            boolean dateAdded = onlineDates.add(currentDate);
            boolean checkpointSaved = processCompletedDates();

            if (dateAdded && !checkpointSaved) {
                if (!saveData()) {
                    plugin.getLogger().severe(
                            "Could not save streak data during scheduled processing."
                    );
                }
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().severe(
                    "Streak processing failed. The global checkpoint "
                            + "must not advance for an incomplete date."
            );

            plugin.getLogger().log(
                    java.util.logging.Level.SEVERE,
                    "Streak processing exception",
                    exception
            );
        } finally {
            processingLock.unlock();
        }
    }

    public void shutdown() {
        enabled = false;

        if (processingTask != null) {
            processingTask.cancel();
            processingTask = null;
        }

        boolean locked = false;
        try {
            locked = processingLock.tryLock(2L, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }

        try {
            if (zone != null) {
                onlineDates.add(LocalDate.now(zone));
            }

            saveData();
            storage.close();
        } finally {
            if (locked) {
                processingLock.unlock();
            }
        }
    }

    public void reload() {
        plugin.reloadConfig();
        rewardConfig = RewardConfig.load(plugin);
    }

    public RewardConfig getRewardConfig() {
        if (rewardConfig == null) {
            rewardConfig = RewardConfig.load(plugin);
        }
        return rewardConfig;
    }

    public RewardService getRewardService() {
        return rewardService;
    }

    public void deliverQueuedRewards(Player player) {
        if (dataLoaded && isRunning()) {
            rewardService.deliverQueuedRewards(player);
        }
    }

    public int getQueuedRewardCount(UUID uuid) {
        PlayerData player = players.get(uuid);
        return player == null ? 0 : player.getQueuedRewards().size();
    }

    public Set<Integer> getClaimedStreakMilestones(UUID uuid) {
        PlayerData player = players.get(uuid);
        return player == null ? Set.of() : player.getClaimedStreakMilestones();
    }

    public Set<Integer> getClaimedReferralMilestones(UUID uuid) {
        PlayerData player = players.get(uuid);
        return player == null ? Set.of() : player.getClaimedReferralMilestones();
    }

    public RewardDefinition getNextStreakReward(UUID uuid) {
        int streak = getCurrentStreakIncludingToday(uuid);
        Set<Integer> claimed = getClaimedStreakMilestones(uuid);
        return getRewardConfig().getNextStreakReward(streak, claimed);
    }

    public long getDailyRequirementSeconds() {
        if (dailyAPI != null) {
            return dailyAPI.getRequiredDailySeconds();
        }
        return Math.max(1L, plugin.getConfig().getLong("login-streak.required-active-minutes-per-day", 10L)) * 60L;
    }

    public boolean isRunning() {
        return enabled && plugin.isEnabled();
    }

    public int getCurrentStreak(UUID uuid) {
        PlayerData player = players.get(uuid);
        return player == null ? 0 : player.getCurrentStreak();
    }

    public int getLongestStreak(UUID uuid) {
        PlayerData player = players.get(uuid);
        return player == null ? 0 : player.getLongestStreak();
    }

    public int getStreakSeasonalKeys(UUID uuid) {
    PlayerData player = players.get(uuid);
    return player == null ? 0 : player.getStreakSeasonalKeys();
}

public int getReferralSeasonalKeys(UUID uuid) {
    PlayerData player = players.get(uuid);
    return player == null ? 0 : player.getReferralSeasonalKeys();
}

    public LocalDate getLastQualifiedDate(UUID uuid) {
        PlayerData player = players.get(uuid);
        return player == null ? null : player.getLastQualifiedDate();
    }

    public int getRewardTarget() {
        return getRewardConfig().getCycleDays();
    }

    public String getPlayerName(UUID uuid) {
        PlayerData player = players.get(uuid);

        if (player != null && !player.getName().isBlank()) {
            return player.getName();
        }

        String apiName = dailyAPI == null
                ? null
                : dailyAPI.getLastKnownName(uuid);

        return apiName == null ? "Unknown" : apiName;
    }

    private boolean processCompletedDates() {
        if (!enabled || dailyAPI == null || zone == null) {
            return false;
        }

        boolean savedAny = false;
        LocalDate yesterday = LocalDate.now(zone).minusDays(1);

        if (rewardsData.getLastProcessedDate() == null) {
            LocalDate trackingStart = rewardsData.getTrackingStartDate();

            if (trackingStart == null) {
                plugin.getLogger().severe(
                        "Tracking start date is missing. "
                                + "Cannot process completed dates."
                );
                return false;
            }

            rewardsData.setLastProcessedDate(
                    trackingStart.minusDays(1)
            );

            if (!saveData()) {
                plugin.getLogger().severe(
                        "Could not save the initial processing checkpoint."
                );
                return false;
            }

            savedAny = true;
        }

        LocalDate lastProcessed =
                rewardsData.getLastProcessedDate();

        for (LocalDate date = lastProcessed.plusDays(1);
             !date.isAfter(yesterday);
             date = date.plusDays(1)) {

            if (!enabled || !plugin.isEnabled()) {
                return savedAny;
            }

            if (!onlineDates.contains(date)) {
                // The server was fully offline on this date.
                rewardsData.setLastProcessedDate(date);

                if (!saveData()) {
                    rewardsData.setLastProcessedDate(
                            date.minusDays(1)
                    );

                    plugin.getLogger().severe(
                            "Could not save the checkpoint for offline date "
                                    + date + ". Processing paused."
                    );
                    return savedAny;
                }

                savedAny = true;
                plugin.getLogger().info(
                        "Preserving streaks for fully offline date " + date
                );
                continue;
            }

            try {
                if (!processDateForPlayers(date)) {
                    return savedAny;
                }
            } catch (RuntimeException exception) {
                plugin.getLogger().log(
                        java.util.logging.Level.SEVERE,
                        "Could not finish processing " + date
                                + ". The global checkpoint was not advanced.",
                        exception
                );
                return savedAny;
            }

            LocalDate previousCheckpoint =
                    rewardsData.getLastProcessedDate();

            rewardsData.setLastProcessedDate(date);

            if (!saveData()) {
                rewardsData.setLastProcessedDate(previousCheckpoint);

                plugin.getLogger().severe(
                        "Could not save the checkpoint for " + date
                                + ". Processing paused."
                );
                return savedAny;
            }

            savedAny = true;
        }

        return savedAny;
    }

    private boolean processDateForPlayers(LocalDate date) {
        if (streakProcessor != null) {
            return streakProcessor.processDate(date);
        }
        return true;
    }

    private boolean loadData() {
    RewardsStorage.LoadResult result = storage.load();

    if (!result.isSuccessful()) {
        return false;
    }

    RewardsData loaded = result.getRewardsData();

    players.clear();
    players.putAll(loaded.getPlayers());

    onlineDates.clear();
    onlineDates.addAll(loaded.getOnlineDates());

    rewardsData.setTrackingStartDate(
            loaded.getTrackingStartDate()
    );
    rewardsData.setLastProcessedDate(
            loaded.getLastProcessedDate()
    );

    return true;
}

    private boolean saveData() {
        return storage.save(rewardsData);
    }

    public boolean isDataLoaded() {
    return dataLoaded;
}

    public RewardsData getRewardsData() {
    return rewardsData;
}

public RewardsStorage getStorage() {
    return storage;
}

    public int getCurrentStreakIncludingToday(UUID uuid) {
        PlayerData player = players.get(uuid);

        int streak = player == null
                ? 0
                : player.getCurrentStreak();

        if (dailyAPI == null
                || zone == null
                || rewardsData.getTrackingStartDate() == null) {
            return streak;
        }

        LocalDate today = LocalDate.now(zone);

        LocalDate playerLastProcessedDate =
                player == null
                        ? null
                        : player.getLastProcessedDate();

        boolean todayAlreadyProcessed =
                playerLastProcessedDate != null
                        && !today.isAfter(playerLastProcessedDate);

        if (!todayAlreadyProcessed
                && !today.isBefore(
                        rewardsData.getTrackingStartDate()
                )
                && dailyAPI.getEligibleSeconds(uuid, today)
                        >= dailyAPI.getRequiredDailySeconds()) {
            streak++;
        }

        return streak;
    }

    public List<PendingClaim> getPendingClaims() {
        List<PendingClaim> pendingClaims = new ArrayList<>();

        for (Map.Entry<UUID, PlayerData> entry : players.entrySet()) {
            PlayerData.Snapshot snapshot = entry.getValue().snapshot();

            if (snapshot.pendingRewardId() != null) {
                pendingClaims.add(new PendingClaim(
                        entry.getKey(),
                        getPlayerName(entry.getKey()),
                        snapshot.pendingRewardId(),
                        snapshot.rewardAttempted()
                ));
            }
        }

        return List.copyOf(pendingClaims);
    }

public static final class PendingClaim {
    private final UUID uuid;
    private final String playerName;
    private final String rewardId;
    private final boolean attempted;

    public PendingClaim(
            UUID uuid,
            String playerName,
            String rewardId,
            boolean attempted
    ) {
        this.uuid = uuid;
        this.playerName = playerName;
        this.rewardId = rewardId;
        this.attempted = attempted;
    }

    public UUID getUuid() {
        return uuid;
    }

    public String getPlayerName() {
        return playerName;
    }

    public String getRewardId() {
        return rewardId;
    }

    public boolean wasAttempted() {
        return attempted;
    }
}
}
