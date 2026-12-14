
package com.kzrewards.model;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

public final class PlayerData {

    private String name = "";
    private int currentStreak;
    private int longestStreak;
    private LocalDate lastProcessedDate;
    private LocalDate lastQualifiedDate;
    private String pendingRewardId;
    private boolean rewardAttempted;
    private boolean referralMilestoneClaimed;
    private int streakSeasonalKeys;
    private int referralSeasonalKeys;
    private final Set<Integer> claimedStreakMilestones = new TreeSet<>();
    private final Set<Integer> claimedReferralMilestones = new TreeSet<>();
    private final List<QueuedReward> queuedRewards = new ArrayList<>();
    private long changeVersion;
    private long savedVersion;

    public PlayerData() {
    }

    public synchronized String getName() {
        return name;
    }

    public synchronized void setName(String name) {
        String normalized = name == null ? "" : name;
        if (!normalized.equals(this.name)) {
            this.name = normalized;
            changeVersion++;
        }
    }

    public synchronized int getCurrentStreak() {
        return currentStreak;
    }

    public synchronized void setCurrentStreak(int currentStreak) {
        int clamped = Math.max(0, currentStreak);
        if (clamped != this.currentStreak) {
            this.currentStreak = clamped;
            changeVersion++;
        }
    }

    public synchronized int getLongestStreak() {
        return longestStreak;
    }

    public synchronized void setLongestStreak(int longestStreak) {
        int clamped = Math.max(0, longestStreak);
        if (clamped != this.longestStreak) {
            this.longestStreak = clamped;
            changeVersion++;
        }
    }

    public synchronized LocalDate getLastProcessedDate() {
        return lastProcessedDate;
    }

    public synchronized void setLastProcessedDate(LocalDate lastProcessedDate) {
        if (lastProcessedDate == null ? this.lastProcessedDate != null : !lastProcessedDate.equals(this.lastProcessedDate)) {
            this.lastProcessedDate = lastProcessedDate;
            changeVersion++;
        }
    }

    public synchronized LocalDate getLastQualifiedDate() {
        return lastQualifiedDate;
    }

    public synchronized void setLastQualifiedDate(LocalDate lastQualifiedDate) {
        if (lastQualifiedDate == null ? this.lastQualifiedDate != null : !lastQualifiedDate.equals(this.lastQualifiedDate)) {
            this.lastQualifiedDate = lastQualifiedDate;
            changeVersion++;
        }
    }

    public synchronized String getPendingRewardId() {
        return pendingRewardId;
    }

    public synchronized void setPendingRewardId(String pendingRewardId) {
        if (pendingRewardId == null ? this.pendingRewardId != null : !pendingRewardId.equals(this.pendingRewardId)) {
            this.pendingRewardId = pendingRewardId;
            changeVersion++;
        }
    }

    public synchronized boolean isRewardAttempted() {
        return rewardAttempted;
    }

    public synchronized void setRewardAttempted(boolean rewardAttempted) {
        if (rewardAttempted != this.rewardAttempted) {
            this.rewardAttempted = rewardAttempted;
            changeVersion++;
        }
    }

    public synchronized boolean isReferralMilestoneClaimed() {
        return referralMilestoneClaimed;
    }

    public synchronized void setReferralMilestoneClaimed(boolean referralMilestoneClaimed) {
        if (referralMilestoneClaimed != this.referralMilestoneClaimed) {
            this.referralMilestoneClaimed = referralMilestoneClaimed;
            changeVersion++;
        }
    }

    public synchronized int getStreakSeasonalKeys() {
        return streakSeasonalKeys;
    }

    public synchronized void setStreakSeasonalKeys(int streakSeasonalKeys) {
        int clamped = Math.max(0, streakSeasonalKeys);
        if (clamped != this.streakSeasonalKeys) {
            this.streakSeasonalKeys = clamped;
            changeVersion++;
        }
    }

    public synchronized int getReferralSeasonalKeys() {
        return referralSeasonalKeys;
    }

    public synchronized void setReferralSeasonalKeys(int referralSeasonalKeys) {
        int clamped = Math.max(0, referralSeasonalKeys);
        if (clamped != this.referralSeasonalKeys) {
            this.referralSeasonalKeys = clamped;
            changeVersion++;
        }
    }

    public synchronized boolean hasClaimedStreakMilestone(int day) {
        return claimedStreakMilestones.contains(day);
    }

    public synchronized boolean markStreakMilestoneClaimed(int day) {
        if (claimedStreakMilestones.add(day)) {
            changeVersion++;
            return true;
        }
        return false;
    }

    public synchronized void clearClaimedStreakMilestones() {
        if (!claimedStreakMilestones.isEmpty()) {
            claimedStreakMilestones.clear();
            changeVersion++;
        }
    }

    public synchronized Set<Integer> getClaimedStreakMilestones() {
        return Set.copyOf(claimedStreakMilestones);
    }

    public synchronized void loadClaimedStreakMilestones(Set<Integer> days) {
        claimedStreakMilestones.clear();
        if (days != null) {
            claimedStreakMilestones.addAll(days);
        }
    }

    public synchronized boolean hasClaimedReferralMilestone(int milestone) {
        return claimedReferralMilestones.contains(milestone);
    }

    public synchronized boolean markReferralMilestoneClaimed(int milestone) {
        if (claimedReferralMilestones.add(milestone)) {
            changeVersion++;
            return true;
        }
        return false;
    }

    public synchronized void unmarkReferralMilestoneClaimed(int milestone) {
        if (claimedReferralMilestones.remove(milestone)) {
            changeVersion++;
        }
    }

    public synchronized Set<Integer> getClaimedReferralMilestones() {
        return Set.copyOf(claimedReferralMilestones);
    }

    public synchronized void loadClaimedReferralMilestones(Set<Integer> milestones) {
        claimedReferralMilestones.clear();
        if (milestones != null) {
            claimedReferralMilestones.addAll(milestones);
        }
    }

    public synchronized List<QueuedReward> getQueuedRewards() {
        return List.copyOf(queuedRewards);
    }

    public synchronized void addQueuedReward(QueuedReward reward) {
        if (reward == null) {
            return;
        }
        for (QueuedReward existing : queuedRewards) {
            if (existing.claimId().equals(reward.claimId())) {
                return;
            }
        }
        queuedRewards.add(reward);
        changeVersion++;
    }

    public synchronized boolean removeQueuedReward(String claimId) {
        boolean removed = queuedRewards.removeIf(r -> r.claimId().equals(claimId));
        if (removed) {
            changeVersion++;
        }
        return removed;
    }

    public synchronized void loadQueuedRewards(List<QueuedReward> rewards) {
        queuedRewards.clear();
        if (rewards != null) {
            queuedRewards.addAll(rewards);
        }
    }

    public synchronized void loadBaseFields(
            String name,
            int currentStreak,
            int longestStreak,
            LocalDate lastProcessedDate,
            LocalDate lastQualifiedDate,
            String pendingRewardId,
            boolean rewardAttempted,
            boolean referralMilestoneClaimed,
            int streakSeasonalKeys,
            int referralSeasonalKeys
    ) {
        this.name = name == null ? "" : name;
        this.currentStreak = Math.max(0, currentStreak);
        this.longestStreak = Math.max(this.currentStreak, longestStreak);
        this.lastProcessedDate = lastProcessedDate;
        this.lastQualifiedDate = lastQualifiedDate;
        this.pendingRewardId = pendingRewardId;
        this.rewardAttempted = rewardAttempted;
        this.referralMilestoneClaimed = referralMilestoneClaimed;
        this.streakSeasonalKeys = Math.max(0, streakSeasonalKeys);
        this.referralSeasonalKeys = Math.max(0, referralSeasonalKeys);
    }

    public synchronized boolean isDirty() {
        return changeVersion != savedVersion;
    }

    public synchronized void markDirty() {
        changeVersion++;
    }

    public synchronized void markSaved(long version) {
        savedVersion = version;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(
                name,
                currentStreak,
                longestStreak,
                lastProcessedDate,
                lastQualifiedDate,
                pendingRewardId,
                rewardAttempted,
                referralMilestoneClaimed,
                streakSeasonalKeys,
                referralSeasonalKeys,
                Set.copyOf(claimedStreakMilestones),
                Set.copyOf(claimedReferralMilestones),
                List.copyOf(queuedRewards),
                changeVersion
        );
    }

    public record Snapshot(
            String name,
            int currentStreak,
            int longestStreak,
            LocalDate lastProcessedDate,
            LocalDate lastQualifiedDate,
            String pendingRewardId,
            boolean rewardAttempted,
            boolean referralMilestoneClaimed,
            int streakSeasonalKeys,
            int referralSeasonalKeys,
            Set<Integer> claimedStreakMilestones,
            Set<Integer> claimedReferralMilestones,
            List<QueuedReward> queuedRewards,
            long version
    ) {
    }
}
