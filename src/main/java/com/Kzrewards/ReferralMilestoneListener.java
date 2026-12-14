package com.kzrewards;

import com.kzrewards.config.RewardConfig;
import com.kzrewards.model.PlayerData;
import com.kzrewards.model.QueuedReward;
import com.kzrewards.model.RewardDefinition;
import com.kzrewards.model.RewardsData;
import com.kzrewards.rewards.RewardService;
import com.kzrewards.storage.RewardsStorage;
import com.kibbelsreferals.event.ReferralSuccessEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Level;

public final class ReferralMilestoneListener implements Listener {

    private final JavaPlugin plugin;
    private final RewardsData rewardsData;
    private final RewardsStorage storage;
    private final RewardService rewardService;
    private final Supplier<RewardConfig> rewardConfigSupplier;

    public ReferralMilestoneListener(
            JavaPlugin plugin,
            RewardsData rewardsData,
            RewardsStorage storage,
            RewardService rewardService,
            Supplier<RewardConfig> rewardConfigSupplier
    ) {
        this.plugin = plugin;
        this.rewardsData = rewardsData;
        this.storage = storage;
        this.rewardService = rewardService;
        this.rewardConfigSupplier = rewardConfigSupplier;
    }

    @EventHandler
    public void onReferralSuccess(ReferralSuccessEvent event) {
        RewardConfig rewardConfig = rewardConfigSupplier.get();
        int totalReferrals = event.getTotalReferrals();
        UUID inviterUuid = event.getInviterUuid();

        PlayerData player = rewardsData.getPlayers()
                .computeIfAbsent(inviterUuid, uuid -> new PlayerData());

        List<RewardDefinition> unlocked = new ArrayList<>();
        String cachedName;

        synchronized (player) {
            for (RewardDefinition def : rewardConfig.getReferralRewards().values()) {
                if (totalReferrals >= def.milestone()
                        && !player.hasClaimedReferralMilestone(def.milestone())) {
                    player.markReferralMilestoneClaimed(def.milestone());
                    unlocked.add(def);
                }
            }

            if (unlocked.isEmpty()) {
                return;
            }

            player.setReferralMilestoneClaimed(true);
            cachedName = player.getName();
        }

        Player onlineInviter = plugin.getServer().getPlayer(inviterUuid);
        String resolvedOnlineName = onlineInviter != null ? onlineInviter.getName() : null;

        plugin.getServer().getAsyncScheduler().runNow(plugin, asyncTask -> {
            if (!plugin.isEnabled()) {
                rollbackClaims(player, unlocked);
                return;
            }

            String playerName = resolvedOnlineName;
            if (playerName == null || playerName.isBlank()) {
                playerName = cachedName;
            }
            if (playerName == null || playerName.isBlank()) {
                playerName = plugin.getServer().getOfflinePlayer(inviterUuid).getName();
            }
            if (playerName == null || playerName.isBlank()) {
                playerName = inviterUuid.toString();
            }

            player.setName(playerName);

            if (!storage.save(rewardsData)) {
                rollbackClaims(player, unlocked);
                plugin.getLogger().severe(
                        "Could not save referral milestone claim(s) for "
                                + playerName + ". Rewards were not dispatched."
                );
                return;
            }

            String fallbackMsg = plugin.getConfig().getString(
                    "notifications.referral-reward.message",
                    "&a&lReferral Reward! &7You've received a Seasonal Key!"
            );

            boolean anyChanged = false;
            for (RewardDefinition def : unlocked) {
                List<String> commands = def.renderCommands(inviterUuid, playerName, totalReferrals, true);
                if (commands.isEmpty()) {
                    continue;
                }

                String message = def.renderMessage(inviterUuid, playerName, totalReferrals, true, fallbackMsg);
                String broadcast = def.renderBroadcast(inviterUuid, playerName, totalReferrals, true);

                Player currentOnline = plugin.getServer().getPlayer(inviterUuid);
                if (def.requireOnline() && (currentOnline == null || !currentOnline.isOnline())) {
                    player.addQueuedReward(new QueuedReward(
                            inviterUuid + ":ref:" + def.milestone(),
                            "referral",
                            def.milestone(),
                            def.name(),
                            commands,
                            message,
                            broadcast,
                            def.countAsSeasonalKey(),
                            System.currentTimeMillis()
                    ));
                    anyChanged = true;
                    plugin.getLogger().info(
                            "Queued referral milestone " + def.milestone()
                                    + " reward for " + playerName + " until next login."
                    );
                    continue;
                }

                boolean allDispatched = true;
                for (String cmd : commands) {
                    AtomicBoolean started = new AtomicBoolean(false);
                    try {
                        if (!rewardService.dispatchConsoleCommand(cmd, started)) {
                            allDispatched = false;
                            plugin.getLogger().severe(
                                    "Referral reward command returned false for " + playerName + ": " + cmd
                            );
                            break;
                        }
                    } catch (RuntimeException exception) {
                        allDispatched = false;
                        plugin.getLogger().log(
                                Level.SEVERE,
                                "Referral reward dispatch failed for " + playerName,
                                exception
                        );
                        break;
                    }
                }

                if (allDispatched) {
                    rewardService.notifyPlayer(inviterUuid, "notifications.referral-reward.enabled", message);
                    rewardService.broadcastMessage(broadcast);

                    if (def.countAsSeasonalKey()) {
                        synchronized (player) {
                            player.setReferralSeasonalKeys(player.getReferralSeasonalKeys() + 1);
                        }
                        anyChanged = true;
                    }

                    plugin.getLogger().info(
                            "Referral milestone " + def.milestone() + " (" + def.name()
                                    + ") granted to " + playerName
                                    + " at " + totalReferrals + " qualified referrals."
                    );
                }
            }

            if (anyChanged) {
                storage.save(rewardsData);
            }
        });
    }

    private void rollbackClaims(PlayerData player, List<RewardDefinition> unlocked) {
        synchronized (player) {
            for (RewardDefinition def : unlocked) {
                player.unmarkReferralMilestoneClaimed(def.milestone());
            }
            if (player.getClaimedReferralMilestones().isEmpty()) {
                player.setReferralMilestoneClaimed(false);
            }
        }
    }
}
