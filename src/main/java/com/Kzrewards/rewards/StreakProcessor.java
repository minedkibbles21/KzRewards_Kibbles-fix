package com.kzrewards.rewards;

import com.kzdaily.KzDailyAPI;
import com.kzrewards.config.RewardConfig;
import com.kzrewards.model.PlayerData;
import com.kzrewards.model.RewardDefinition;
import com.kzrewards.model.RewardsData;
import com.kzrewards.storage.RewardsStorage;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class StreakProcessor {

    private final JavaPlugin plugin;
    private final KzDailyAPI dailyAPI;
    private final RewardsData rewardsData;
    private final RewardsStorage storage;
    private final RewardService rewardService;
    private final Supplier<RewardConfig> rewardConfigSupplier;
    private final BooleanSupplier runningCheck;

    public StreakProcessor(
            JavaPlugin plugin,
            KzDailyAPI dailyAPI,
            RewardsData rewardsData,
            RewardsStorage storage,
            RewardService rewardService,
            Supplier<RewardConfig> rewardConfigSupplier,
            BooleanSupplier runningCheck
    ) {
        this.plugin = plugin;
        this.dailyAPI = dailyAPI;
        this.rewardsData = rewardsData;
        this.storage = storage;
        this.rewardService = rewardService;
        this.rewardConfigSupplier = rewardConfigSupplier;
        this.runningCheck = runningCheck;
    }

    public boolean processDate(LocalDate date) {
        RewardConfig rewardConfig = rewardConfigSupplier.get();
        long requiredSeconds = dailyAPI.getRequiredDailySeconds();
        List<UpdatedPlayer> unsavedUpdates = new ArrayList<>();

        for (UUID uuid : dailyAPI.getTrackedPlayers()) {
            if (!runningCheck.getAsBoolean()) {
                restoreAll(unsavedUpdates);
                return false;
            }

            PlayerData player = rewardsData.getPlayers()
                    .computeIfAbsent(uuid, ignored -> new PlayerData());

            String name = dailyAPI.getLastKnownName(uuid);
            long seconds = dailyAPI.getEligibleSeconds(uuid, date);
            boolean qualified = seconds >= requiredSeconds;

            PlayerSnapshot previous;
            String logMessage;
            RewardDefinition milestoneReward = null;
            boolean shouldAttemptReward = false;

            synchronized (player) {
                LocalDate lastProcessed = player.getLastProcessedDate();
                if (lastProcessed != null && !date.isAfter(lastProcessed)) {
                    continue;
                }

                previous = new PlayerSnapshot(player);

                if (name != null && !name.isBlank()) {
                    player.setName(name);
                }

                if (qualified) {
                    int newStreak = player.getCurrentStreak() + 1;
                    player.setCurrentStreak(newStreak);
                    player.setLastQualifiedDate(date);

                    if (newStreak > player.getLongestStreak()) {
                        player.setLongestStreak(newStreak);
                    }

                    logMessage = player.getName() + " qualified on " + date
                            + ". Streak: " + newStreak;

                    milestoneReward = rewardConfig.getStreakReward(newStreak);
                    if (milestoneReward != null && !player.hasClaimedStreakMilestone(newStreak)) {
                        shouldAttemptReward = true;
                    } else if (rewardConfig.isResetAfterCycle()
                            && newStreak >= rewardConfig.getCycleDays()) {
                        player.setCurrentStreak(0);
                        player.clearClaimedStreakMilestones();
                    }
                } else {
                    if (player.getCurrentStreak() > 0) {
                        logMessage = "Resetting " + player.getName()
                                + "'s streak after missing " + date;
                    } else {
                        logMessage = null;
                    }

                    player.setCurrentStreak(0);
                    player.clearClaimedStreakMilestones();
                }

                player.setLastProcessedDate(date);
            }

            if (logMessage != null) {
                plugin.getLogger().info(logMessage);
            }

            unsavedUpdates.add(new UpdatedPlayer(player, previous));

            if (shouldAttemptReward) {
                if (!storage.save(rewardsData)) {
                    restoreAll(unsavedUpdates);

                    plugin.getLogger().severe(
                            "Could not save streak data for " + player.getName()
                                    + " on " + date
                                    + ". In-memory updates were restored."
                    );

                    throw new IllegalStateException(
                            "Streak data save failed for " + uuid + " on " + date
                    );
                }

                unsavedUpdates.clear();
                rewardService.attemptReward(
                        uuid,
                        player,
                        date,
                        milestoneReward,
                        rewardConfig.getCycleDays(),
                        rewardConfig.isResetAfterCycle()
                );
            }
        }

        if (!unsavedUpdates.isEmpty()) {
            if (!runningCheck.getAsBoolean()) {
                restoreAll(unsavedUpdates);
                return false;
            }

            if (!storage.save(rewardsData)) {
                restoreAll(unsavedUpdates);

                plugin.getLogger().severe(
                        "Could not save streak data for " + date
                                + ". In-memory updates were restored."
                );

                throw new IllegalStateException("Streak data save failed on " + date);
            }
        }

        return true;
    }

    private void restoreAll(List<UpdatedPlayer> updates) {
        for (int i = updates.size() - 1; i >= 0; i--) {
            UpdatedPlayer update = updates.get(i);
            synchronized (update.player) {
                update.previous.restore(update.player);
            }
        }
    }

    private record UpdatedPlayer(
            PlayerData player,
            PlayerSnapshot previous
    ) {
    }

    private static final class PlayerSnapshot {
        private final String name;
        private final int currentStreak;
        private final int longestStreak;
        private final LocalDate lastProcessedDate;
        private final LocalDate lastQualifiedDate;
        private final String pendingRewardId;
        private final boolean rewardAttempted;
        private final Set<Integer> claimedStreakMilestones;

        private PlayerSnapshot(PlayerData player) {
            this.name = player.getName();
            this.currentStreak = player.getCurrentStreak();
            this.longestStreak = player.getLongestStreak();
            this.lastProcessedDate = player.getLastProcessedDate();
            this.lastQualifiedDate = player.getLastQualifiedDate();
            this.pendingRewardId = player.getPendingRewardId();
            this.rewardAttempted = player.isRewardAttempted();
            this.claimedStreakMilestones = player.getClaimedStreakMilestones();
        }

        private void restore(PlayerData player) {
            player.setName(name);
            player.setCurrentStreak(currentStreak);
            player.setLongestStreak(longestStreak);
            player.setLastProcessedDate(lastProcessedDate);
            player.setLastQualifiedDate(lastQualifiedDate);
            player.setPendingRewardId(pendingRewardId);
            player.setRewardAttempted(rewardAttempted);
            player.loadClaimedStreakMilestones(claimedStreakMilestones);
            player.markDirty();
        }
    }
}
