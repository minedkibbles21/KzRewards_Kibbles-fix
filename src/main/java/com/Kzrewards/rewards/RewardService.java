package com.kzrewards.rewards;

import com.kzrewards.model.PlayerData;
import com.kzrewards.model.QueuedReward;
import com.kzrewards.model.RewardDefinition;
import com.kzrewards.model.RewardsData;
import com.kzrewards.storage.RewardsStorage;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;

public final class RewardService {

    private static final long COMMAND_DISPATCH_TIMEOUT_MILLIS = 15_000L;

    private final JavaPlugin plugin;
    private final RewardsStorage storage;
    private final RewardsData rewardsData;
    private final BooleanSupplier runningCheck;
    private final Set<String> deliveringClaims = ConcurrentHashMap.newKeySet();

    public RewardService(
            JavaPlugin plugin,
            RewardsStorage storage,
            RewardsData rewardsData,
            BooleanSupplier runningCheck
    ) {
        this.plugin = plugin;
        this.storage = storage;
        this.rewardsData = rewardsData;
        this.runningCheck = runningCheck;
    }

    public boolean attemptReward(
            UUID uuid,
            PlayerData player,
            LocalDate date,
            RewardDefinition reward,
            int cycleDays,
            boolean resetAfterCycle
    ) {
        String playerName;
        int currentStreak;
        List<String> commands;
        String claimId = uuid + ":" + date + ":day" + reward.milestone();

        synchronized (player) {
            if (player.getPendingRewardId() != null && player.isRewardAttempted()) {
                plugin.getLogger().severe(
                        "Reward claim " + player.getPendingRewardId()
                                + " for " + player.getName()
                                + " requires manual review. Not retrying."
                );
                return false;
            }

            playerName = player.getName();
            currentStreak = player.getCurrentStreak();
            commands = reward.renderCommands(uuid, playerName, currentStreak, false);

            if (commands.isEmpty()) {
                plugin.getLogger().warning(
                        "No commands configured for streak day " + reward.milestone()
                                + " (" + reward.name() + ")."
                );
                player.markStreakMilestoneClaimed(reward.milestone());
                if (resetAfterCycle && currentStreak >= cycleDays) {
                    player.setCurrentStreak(0);
                    player.clearClaimedStreakMilestones();
                }
                storage.save(rewardsData);
                return true;
            }

            String defaultMsg = plugin.getConfig().getString(
                    "notifications.streak-reward.message",
                    "&6&lStreak Reward! &7You've received &e1 Seasonal Key!"
            );
            String renderedMsg = reward.renderMessage(uuid, playerName, currentStreak, false, defaultMsg);
            String renderedBroadcast = reward.renderBroadcast(uuid, playerName, currentStreak, false);

            if (reward.requireOnline() && !isPlayerOnline(uuid)) {
                player.addQueuedReward(new QueuedReward(
                        claimId,
                        "streak",
                        reward.milestone(),
                        reward.name(),
                        commands,
                        renderedMsg,
                        renderedBroadcast,
                        reward.countAsSeasonalKey(),
                        System.currentTimeMillis()
                ));
                player.markStreakMilestoneClaimed(reward.milestone());
                if (resetAfterCycle && currentStreak >= cycleDays) {
                    player.setCurrentStreak(0);
                    player.clearClaimedStreakMilestones();
                }
                if (!storage.save(rewardsData)) {
                    plugin.getLogger().severe(
                            "Could not save queued streak reward for " + playerName + "."
                    );
                    return false;
                }
                plugin.getLogger().info(
                        "Queued online-only Day " + reward.milestone()
                                + " reward for " + playerName + " until next login."
                );
                return true;
            }

            if (player.getPendingRewardId() == null) {
                player.setPendingRewardId(claimId);
            }
            player.setRewardAttempted(true);
        }

        if (!storage.save(rewardsData)) {
            synchronized (player) {
                player.setRewardAttempted(false);
            }
            plugin.getLogger().severe(
                    "Could not persist the reward attempt for "
                            + playerName + ". The command was not dispatched."
            );
            return false;
        }

        boolean dispatched = dispatchCommandsSafely(uuid, player, playerName, commands);
        if (!dispatched) {
            return false;
        }

        String defaultMsg = plugin.getConfig().getString(
                "notifications.streak-reward.message",
                "&6&lStreak Reward! &7You've received &e1 Seasonal Key!"
        );
        String msg = reward.renderMessage(uuid, playerName, currentStreak, false, defaultMsg);
        String broadcast = reward.renderBroadcast(uuid, playerName, currentStreak, false);

        notifyPlayer(uuid, "notifications.streak-reward.enabled", msg);
        broadcastMessage(broadcast);

        synchronized (player) {
            if (reward.countAsSeasonalKey()) {
                player.setStreakSeasonalKeys(player.getStreakSeasonalKeys() + 1);
            }
            player.markStreakMilestoneClaimed(reward.milestone());
            if (resetAfterCycle && player.getCurrentStreak() >= cycleDays) {
                player.setCurrentStreak(0);
                player.clearClaimedStreakMilestones();
            }
        }

        if (!storage.save(rewardsData)) {
            plugin.getLogger().severe(
                    "The reward command was accepted for " + playerName
                            + ", but the updated streak could not be saved. "
                            + "The pending claim has been retained for review."
            );
            return true;
        }

        String completedRewardId;
        synchronized (player) {
            completedRewardId = player.getPendingRewardId();
            player.setPendingRewardId(null);
            player.setRewardAttempted(false);
        }

        if (!storage.save(rewardsData)) {
            synchronized (player) {
                player.setPendingRewardId(completedRewardId);
                player.setRewardAttempted(true);
            }
            plugin.getLogger().severe(
                    "The reward command was accepted for " + playerName
                            + ", but clearing claim " + completedRewardId
                            + " could not be saved. The claim remains pending for manual review."
            );
            return true;
        }

        plugin.getLogger().info(
                "Day " + reward.milestone() + " reward (" + reward.name()
                        + ") accepted for " + playerName + " on " + date + "."
        );
        return true;
    }

    public void deliverQueuedRewards(Player player) {
        UUID uuid = player.getUniqueId();
        PlayerData data = rewardsData.getPlayers().get(uuid);
        if (data == null) {
            return;
        }

        List<QueuedReward> pending = data.getQueuedRewards();
        if (pending.isEmpty()) {
            return;
        }

        String playerName = player.getName();
        plugin.getServer().getAsyncScheduler().runNow(plugin, task -> {
            if (!runningCheck.getAsBoolean()) {
                return;
            }

            boolean changed = false;
            for (QueuedReward queued : pending) {
                if (!runningCheck.getAsBoolean() || !isPlayerOnline(uuid)) {
                    break;
                }
                if (!deliveringClaims.add(queued.claimId())) {
                    continue;
                }

                try {
                    boolean ok = true;
                    for (String cmd : queued.commands()) {
                        String rendered = cmd.replace("{player}", playerName);
                        AtomicBoolean started = new AtomicBoolean(false);
                        try {
                            if (!dispatchConsoleCommand(rendered, started)) {
                                ok = false;
                                plugin.getLogger().severe(
                                        "Queued reward command returned false for " + playerName + ": " + rendered
                                );
                                break;
                            }
                        } catch (RuntimeException exception) {
                            ok = false;
                            plugin.getLogger().log(
                                    Level.SEVERE,
                                    "Failed dispatching queued reward " + queued.claimId() + " for " + playerName,
                                    exception
                            );
                            break;
                        }
                    }

                    if (ok) {
                        synchronized (data) {
                            data.removeQueuedReward(queued.claimId());
                            if (queued.countAsSeasonalKey()) {
                                if (queued.isReferral()) {
                                    data.setReferralSeasonalKeys(data.getReferralSeasonalKeys() + 1);
                                } else {
                                    data.setStreakSeasonalKeys(data.getStreakSeasonalKeys() + 1);
                                }
                            }
                        }
                        changed = true;

                        String notifyKey = queued.isReferral()
                                ? "notifications.referral-reward.enabled"
                                : "notifications.streak-reward.enabled";
                        notifyPlayer(uuid, notifyKey, queued.message());
                        broadcastMessage(queued.broadcast());
                    }
                } finally {
                    deliveringClaims.remove(queued.claimId());
                }
            }

            if (changed) {
                storage.save(rewardsData);
            }
        });
    }

    public boolean dispatchCommandsSafely(
            UUID uuid,
            PlayerData player,
            String playerName,
            List<String> commands
    ) {
        for (String command : commands) {
            AtomicBoolean dispatchStarted = new AtomicBoolean(false);
            boolean dispatched;
            try {
                dispatched = dispatchConsoleCommand(command, dispatchStarted);
            } catch (RuntimeException exception) {
                if (!dispatchStarted.get()) {
                    synchronized (player) {
                        player.setRewardAttempted(false);
                    }
                    storage.save(rewardsData);

                    plugin.getLogger().warning(
                            "Cancelled reward dispatch for " + playerName
                                    + " before execution: " + exception.getMessage()
                    );
                    return false;
                }

                plugin.getLogger().severe(
                        "An exception occurred while dispatching the reward for "
                                + playerName + ". Claim " + player.getPendingRewardId()
                                + " requires manual review. Not retrying."
                );
                plugin.getLogger().severe("Reward dispatch exception: " + exception.getMessage());
                return false;
            }

            if (!dispatched) {
                plugin.getLogger().severe(
                        "The reward command returned false for " + playerName
                                + ". Claim " + player.getPendingRewardId()
                                + " requires manual review."
                );
                return false;
            }
        }
        return true;
    }

    public boolean dispatchConsoleCommand(String command, AtomicBoolean dispatchStarted) {
        if (plugin.getServer().isGlobalTickThread()) {
            dispatchStarted.set(true);
            ConsoleCommandSender console = plugin.getServer().getConsoleSender();
            return plugin.getServer().dispatchCommand(console, command);
        }

        CompletableFuture<Boolean> future = new CompletableFuture<>();

        plugin.getServer().getGlobalRegionScheduler().execute(plugin, () -> {
            if (!dispatchStarted.compareAndSet(false, true)) {
                return;
            }

            try {
                ConsoleCommandSender console = plugin.getServer().getConsoleSender();
                future.complete(plugin.getServer().dispatchCommand(console, command));
            } catch (RuntimeException exception) {
                future.completeExceptionally(exception);
            }
        });

        long deadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(COMMAND_DISPATCH_TIMEOUT_MILLIS);

        while (runningCheck.getAsBoolean()) {
            long remainingMillis = TimeUnit.NANOSECONDS.toMillis(
                    deadlineNanos - System.nanoTime()
            );

            if (remainingMillis <= 0L) {
                dispatchStarted.compareAndSet(false, true);
                throw new IllegalStateException(
                        "Timed out waiting for the global region scheduler to dispatch command."
                );
            }

            try {
                return future.get(
                        Math.min(100L, remainingMillis),
                        TimeUnit.MILLISECONDS
                );
            } catch (TimeoutException ignored) {
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                dispatchStarted.compareAndSet(false, true);
                throw new IllegalStateException(
                        "Interrupted while waiting for command dispatch.",
                        exception
                );
            } catch (ExecutionException exception) {
                Throwable cause = exception.getCause();
                if (cause instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new IllegalStateException("Command dispatch failed.", cause);
            }
        }

        if (dispatchStarted.compareAndSet(false, true)) {
            throw new IllegalStateException(
                    "Server shutdown stopped command dispatch before execution."
            );
        }

        throw new IllegalStateException(
                "Server shutdown stopped command dispatch before completion."
        );
    }

    public void notifyPlayer(UUID uuid, String configEnabledPath, String message) {
        if (!plugin.getConfig().getBoolean(configEnabledPath, true)) {
            return;
        }
        if (message == null || message.isBlank()) {
            return;
        }

        Player player = plugin.getServer().getPlayer(uuid);
        if (player == null || !player.isOnline()) {
            return;
        }

        Component formattedMessage = LegacyComponentSerializer.legacyAmpersand().deserialize(message);
        player.getScheduler().run(
                plugin,
                task -> {
                    if (player.isOnline()) {
                        player.sendMessage(formattedMessage);
                    }
                },
                () -> {}
        );
    }

    public void broadcastMessage(String broadcast) {
        if (broadcast == null || broadcast.isBlank()) {
            return;
        }

        Component formatted = LegacyComponentSerializer.legacyAmpersand().deserialize(broadcast);
        if (plugin.getServer().isGlobalTickThread()) {
            plugin.getServer().broadcast(formatted);
        } else {
            plugin.getServer().getGlobalRegionScheduler().execute(
                    plugin,
                    () -> plugin.getServer().broadcast(formatted)
            );
        }
    }

    private boolean isPlayerOnline(UUID uuid) {
        Player player = plugin.getServer().getPlayer(uuid);
        return player != null && player.isOnline();
    }
}
