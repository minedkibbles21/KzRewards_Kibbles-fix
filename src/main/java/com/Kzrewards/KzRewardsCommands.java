
package com.kzrewards;

import com.kibbelsreferals.KibbelsReferalsPlugin;
import com.kzdaily.KzDailyAPI;
import com.kzdaily.KzDailyPlugin;
import com.kzrewards.config.RewardConfig;
import com.kzrewards.model.RewardDefinition;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

public final class KzRewardsCommands implements TabExecutor {

    private static final String ADMIN_PERMISSION = "kzrewards.admin";

    private final KzRewardsPlugin plugin;
    private final DailyPlaytimeRewards dailyPlaytimeRewards;

    public KzRewardsCommands(
            KzRewardsPlugin plugin,
            DailyPlaytimeRewards dailyPlaytimeRewards
    ) {
        this.plugin = plugin;
        this.dailyPlaytimeRewards = dailyPlaytimeRewards;
    }

    @Override
    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        if (!command.getName().equalsIgnoreCase("kzrewards")) {
            return false;
        }

        if (args.length == 0) {
            return handleHelp(sender);
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "help":
                return handleHelp(sender);

            case "info":
                return handleInfo(sender);

            case "version":
                return handleVersion(sender);

            case "status":
                return handleStatus(sender);

            case "streak":
                return handleStreak(sender, args);

            case "rewards":
                return handleRewards(sender);

            case "claim":
                return handleClaim(sender);

            case "refer":
                return handleRefer(sender, args);

            case "reload":
                return handleReload(sender);

            case "debugtime":
                return handleDebugTime(sender, args);

            case "pending":
                return handlePending(sender);

            default:
                sender.sendMessage(
                        "§cUnknown subcommand. Use §f/kzrewards help"
                );
                return true;
        }
    }

    // --------------------------------------------------
    // HELP
    // --------------------------------------------------

    private boolean handleHelp(CommandSender sender) {
        sender.sendMessage("§8§m--------------------------------");
        sender.sendMessage("§b§lKzRewards §7» §fCommand Help");
        sender.sendMessage("");
        sender.sendMessage("§b/kzrewards help §7- Show this help menu");
        sender.sendMessage("§b/kzrewards info §7- Plugin information");
        sender.sendMessage("§b/kzrewards version §7- Show plugin version");
        sender.sendMessage("§b/kzrewards status §7- Show reward system status");
        sender.sendMessage("§b/kzrewards streak §7- View your streak");
        sender.sendMessage("§b/kzrewards rewards §7- View configured streak & referral milestones");
        sender.sendMessage("§b/kzrewards claim §7- Claim queued online rewards");
        sender.sendMessage("§b/kzrewards refer [player] §7- View qualified referrals");

        if (sender.hasPermission(ADMIN_PERMISSION)) {
            sender.sendMessage(
                    "§b/kzrewards streak <player> §7- Inspect an online player's streak"
            );
            sender.sendMessage(
                    "§b/kzrewards reload §7- Reload config.yml and rewards.yml"
            );
            sender.sendMessage(
                    "§b/kzrewards debugtime <player> <yyyy-mm-dd>"
            );
            sender.sendMessage(
                    "§7  Inspect eligible playtime for a date"
            );
            sender.sendMessage(
                    "§b/kzrewards pending §7- Inspect pending reward claims"
            );
        }

        sender.sendMessage("§8§m--------------------------------");
        return true;
    }

    // --------------------------------------------------
    // INFO
    // --------------------------------------------------

    private boolean handleInfo(CommandSender sender) {
        RewardConfig rewardConfig = dailyPlaytimeRewards.getRewardConfig();

        sender.sendMessage("§8§m--------------------------------");
        sender.sendMessage("§b§lKzRewards §7» §fPlugin Information");
        sender.sendMessage("");
        sender.sendMessage("§7Purpose: §fMulti-day playtime streak & referral rewards");
        sender.sendMessage(
                "§7Daily requirement: §b"
                        + getDailyRequirementMinutes() + " minutes"
        );
        sender.sendMessage(
                "§7Cycle target: §b"
                        + rewardConfig.getCycleDays()
                        + " days §7(" + rewardConfig.getStreakRewards().size() + " streak milestones)"
        );
        sender.sendMessage(
                "§7Referral milestones: §b" + rewardConfig.getReferralRewards().size()
        );
        sender.sendMessage("§7Playtime provider: §fKzDaily");
        sender.sendMessage("§7Storage backend: §f" + dailyPlaytimeRewards.getStorage().getStorageType());
        sender.sendMessage("§8§m--------------------------------");
        return true;
    }

    // --------------------------------------------------
    // VERSION
    // --------------------------------------------------

    private boolean handleVersion(CommandSender sender) {
        sender.sendMessage(
                "§bKzRewards §7version §f"
                        + plugin.getPluginMeta().getVersion()
        );
        sender.sendMessage(
                "§7Server platform: §f" + Bukkit.getName()
        );
        return true;
    }

    // --------------------------------------------------
    // STATUS
    // --------------------------------------------------

    private boolean handleStatus(CommandSender sender) {
        RewardConfig rewardConfig = dailyPlaytimeRewards.getRewardConfig();

        sender.sendMessage("§8§m--------------------------------");
        sender.sendMessage("§b§lKzRewards §7» §fSystem Status");
        sender.sendMessage("§7Status: §aEnabled");
        sender.sendMessage(
                "§7Daily requirement: §b"
                        + getDailyRequirementMinutes()
                        + " minutes of eligible active playtime"
        );
        sender.sendMessage(
                "§7Streak cycle: §b"
                        + rewardConfig.getCycleDays()
                        + " days §7(reset after cycle: §f"
                        + (rewardConfig.isResetAfterCycle() ? "Yes" : "No") + "§7)"
        );
        sender.sendMessage(
                "§7Configured milestones: §b"
                        + rewardConfig.getStreakRewards().size() + " streak§7, §b"
                        + rewardConfig.getReferralRewards().size() + " referral"
        );
        sender.sendMessage("§8§m--------------------------------");
        return true;
    }

    // --------------------------------------------------
    // STREAK
    // --------------------------------------------------

    private boolean handleStreak(CommandSender sender, String[] args) {
        Player target;

        if (args.length == 1) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(
                        "§cConsole usage: /kzrewards streak <player>"
                );
                return true;
            }

            target = player;
        } else if (args.length == 2) {
            if (!sender.hasPermission(ADMIN_PERMISSION)) {
                sender.sendMessage(
                        "§cYou don't have permission to inspect another player's streak."
                );
                return true;
            }

            target = Bukkit.getPlayerExact(args[1]);

            if (target == null) {
                sender.sendMessage(
                        "§cThat player must be online to inspect their streak."
                );
                return true;
            }
        } else {
            sender.sendMessage(
                    "§cUsage: /kzrewards streak [player]"
            );
            return true;
        }

        UUID uuid = target.getUniqueId();

        int currentStreak =
                dailyPlaytimeRewards.getCurrentStreakIncludingToday(uuid);

        int longest = dailyPlaytimeRewards.getLongestStreak(uuid);
        int targetDays = dailyPlaytimeRewards.getRewardTarget();

        LocalDate lastQualified =
                dailyPlaytimeRewards.getLastQualifiedDate(uuid);

        sender.sendMessage("§8§m--------------------------------");
        sender.sendMessage("§6§lLogin Streak §8» §f" + target.getName());
        sender.sendMessage(
                "§7Current streak: §6§l" + currentStreak + " §7days"
        );
        sender.sendMessage(
                "§7Reward progress: §e" + currentStreak
                        + "§7/§e" + targetDays + " §7days"
        );
        sender.sendMessage(
                "§7Longest streak: §f" + longest + " days"
        );
        sender.sendMessage(
                "§7Last qualified: §f"
                        + (lastQualified == null
                        ? "No qualifying day recorded"
                        : lastQualified)
        );
        RewardDefinition nextReward = dailyPlaytimeRewards.getNextStreakReward(uuid);
        if (nextReward != null) {
            int remaining = Math.max(0, nextReward.milestone() - currentStreak);
            sender.sendMessage(
                    "§7Next reward: §eDay " + nextReward.milestone()
                            + " §7(" + nextReward.name() + ") in §e"
                            + remaining + " §7qualifying day(s)"
            );
        }

        int queued = dailyPlaytimeRewards.getQueuedRewardCount(uuid);
        if (queued > 0) {
            sender.sendMessage(
                    "§7Queued rewards: §a" + queued + " §7(run §f/kzrewards claim§7)"
            );
        }
        sender.sendMessage("§8§m--------------------------------");
        return true;
    }

    private boolean handleRewards(CommandSender sender) {
        RewardConfig rewardConfig = dailyPlaytimeRewards.getRewardConfig();
        UUID uuid = sender instanceof Player player ? player.getUniqueId() : null;
        int streak = uuid == null ? 0 : dailyPlaytimeRewards.getCurrentStreakIncludingToday(uuid);
        Set<Integer> claimedStreak = uuid == null
                ? Set.of()
                : dailyPlaytimeRewards.getClaimedStreakMilestones(uuid);

        sender.sendMessage("§8§m--------------------------------");
        sender.sendMessage("§b§lKzRewards §7» §fStreak Milestones");

        if (rewardConfig.getStreakRewards().isEmpty()) {
            sender.sendMessage("§7No streak rewards configured.");
        } else {
            for (RewardDefinition def : rewardConfig.getStreakRewards().values()) {
                String tag;
                if (uuid == null) {
                    tag = "§7•";
                } else if (claimedStreak.contains(def.milestone())) {
                    tag = "§a[Claimed]";
                } else if (streak >= def.milestone()) {
                    tag = "§e[Unlocked]";
                } else {
                    tag = "§7[Day " + def.milestone() + "]";
                }
                sender.sendMessage(
                        tag + " §bDay " + def.milestone() + " §7- §f" + def.name()
                );
            }
        }

        if (!rewardConfig.getReferralRewards().isEmpty()) {
            sender.sendMessage("");
            sender.sendMessage("§b§lReferral Milestones");
            Set<Integer> claimedRef = uuid == null
                    ? Set.of()
                    : dailyPlaytimeRewards.getClaimedReferralMilestones(uuid);
            for (RewardDefinition def : rewardConfig.getReferralRewards().values()) {
                String tag = uuid == null
                        ? "§7•"
                        : (claimedRef.contains(def.milestone()) ? "§a[Claimed]" : "§7[Locked]");
                sender.sendMessage(
                        tag + " §b" + def.milestone() + " Referrals §7- §f" + def.name()
                );
            }
        }

        sender.sendMessage("§8§m--------------------------------");
        return true;
    }

    private boolean handleClaim(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("§cOnly players can claim queued rewards.");
            return true;
        }

        int queued = dailyPlaytimeRewards.getQueuedRewardCount(player.getUniqueId());
        if (queued <= 0) {
            sender.sendMessage("§7You have no queued rewards waiting to be claimed.");
            return true;
        }

        dailyPlaytimeRewards.deliverQueuedRewards(player);
        sender.sendMessage("§aDelivering §f" + queued + " §aqueued reward(s)...");
        return true;
    }

    private boolean handleReload(CommandSender sender) {
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            sender.sendMessage("§cYou don't have permission to reload KzRewards.");
            return true;
        }

        dailyPlaytimeRewards.reload();
        RewardConfig rewardConfig = dailyPlaytimeRewards.getRewardConfig();
        sender.sendMessage(
                "§aReloaded KzRewards config and rewards.yml (§f"
                        + rewardConfig.getStreakRewards().size() + " streak§a, §f"
                        + rewardConfig.getReferralRewards().size() + " referral§a milestones)."
        );
        return true;
    }
    // --------------------------------------------------
    // REFERRALS
    // --------------------------------------------------

    private boolean handleRefer(CommandSender sender, String[] args) {
        if (args.length > 2) {
            sender.sendMessage("§cUsage: /kzrewards refer [player]");
            return true;
        }

        if (args.length == 1) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(
                        "§cConsole usage: /kzrewards refer <player>"
                );
                return true;
            }

            sendReferralProgress(sender, player, player.getName());
            return true;
        }

        String targetName = args[1];
        Player online = Bukkit.getPlayerExact(targetName);

        if (online != null) {
            sendReferralProgress(sender, online, targetName);
            return true;
        }

        org.bukkit.OfflinePlayer cached =
                Bukkit.getOfflinePlayerIfCached(targetName);

        if (cached != null) {
            sendReferralProgress(sender, cached, targetName);
            return true;
        }

        // Resolve uncached profiles off the tick thread.
        plugin.getServer().getAsyncScheduler().runNow(plugin, task -> {
            org.bukkit.OfflinePlayer resolved =
                    Bukkit.getOfflinePlayer(targetName);

            runOnSenderThread(
                    sender,
                    () -> sendReferralProgress(sender, resolved, targetName)
            );
        });

        return true;
    }

    private void sendReferralProgress(
            CommandSender sender,
            org.bukkit.OfflinePlayer target,
            String fallbackName
    ) {
        int referrals = -1;

        Plugin referralsPlugin = Bukkit.getPluginManager().getPlugin("KibbelsReferals");
        if (referralsPlugin instanceof KibbelsReferalsPlugin kibbelsReferals
                && referralsPlugin.isEnabled()) {
            referrals = kibbelsReferals.getTotalReferrals(target.getUniqueId());
        } else {
            Plugin placeholderPlugin =
                    Bukkit.getPluginManager().getPlugin("PlaceholderAPI");

            if (placeholderPlugin == null || !placeholderPlugin.isEnabled()) {
                sender.sendMessage(
                        "§cKibbelsReferals is unavailable, so referral counts "
                                + "cannot be retrieved."
                );
                return;
            }

            try {
                Class<?> placeholderAPI = Class.forName(
                        "me.clip.placeholderapi.PlaceholderAPI"
                );

                java.lang.reflect.Method method = placeholderAPI.getMethod(
                        "setPlaceholders",
                        org.bukkit.OfflinePlayer.class,
                        String.class
                );

                String result = (String) method.invoke(
                        null,
                        target,
                        "%kibbelsreferals_referrals%"
                );

                if (result == null
                        || result.isBlank()
                        || result.equalsIgnoreCase("%kibbelsreferals_referrals%")) {
                    sender.sendMessage(
                            "§cThe KibbelsReferals referral placeholder is unavailable."
                    );
                    return;
                }

                try {
                    referrals = Integer.parseInt(result.trim());
                } catch (NumberFormatException exception) {
                    sender.sendMessage(
                            "§cCould not read the referral count. Returned value: "
                                    + result
                    );
                    return;
                }
            } catch (ReflectiveOperationException exception) {
                plugin.getLogger().warning(
                        "Could not retrieve referral count from PlaceholderAPI: "
                                + exception.getMessage()
                );

                sender.sendMessage(
                        "§cUnable to retrieve referrals. Check the server console."
                );
                return;
            }
        }

        RewardConfig rewardConfig = dailyPlaytimeRewards.getRewardConfig();
        Set<Integer> claimed = dailyPlaytimeRewards.getClaimedReferralMilestones(target.getUniqueId());
        RewardDefinition nextRef = rewardConfig.getNextReferralReward(referrals, claimed);

        String targetName = target.getName();

        if (targetName == null || targetName.isBlank()) {
            targetName = (fallbackName != null && !fallbackName.isBlank())
                    ? fallbackName
                    : "You";
        }

        sender.sendMessage("§8§m--------------------------------");
        sender.sendMessage("§b§lKzRewards §7» §fReferral Progress");
        sender.sendMessage("§7Player: §f" + targetName);
        if (nextRef != null) {
            sender.sendMessage(
                    "§7Qualified referrals: §b" + referrals
                            + "§7/§b" + nextRef.milestone()
                            + " §7(§f" + nextRef.name() + "§7)"
            );
            sender.sendMessage(
                    referrals >= nextRef.milestone()
                            ? "§aMilestone reached!"
                            : "§7More referrals needed: §e"
                                    + Math.max(0, nextRef.milestone() - referrals)
            );
        } else {
            sender.sendMessage("§7Qualified referrals: §b" + referrals);
            sender.sendMessage("§aAll configured referral milestones claimed!");
        }
        sender.sendMessage("§8§m--------------------------------");
    }

    private void runOnSenderThread(CommandSender sender, Runnable action) {
        if (sender instanceof Player player) {
            player.getScheduler().run(plugin, task -> action.run(), () -> {});
            return;
        }

        plugin.getServer().getGlobalRegionScheduler().execute(plugin, action);
    }
    // --------------------------------------------------
    // PENDING REWARD CLAIMS
    // --------------------------------------------------

    private boolean handlePending(CommandSender sender) {
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            sender.sendMessage(
                    "§cYou don't have permission to use this command."
            );
            return true;
        }

        List<DailyPlaytimeRewards.PendingClaim> claims =
                dailyPlaytimeRewards.getPendingClaims();

        sender.sendMessage("§8§m--------------------------------");
        sender.sendMessage("§b§lKzRewards §7» §fPending Reward Claims");

        if (claims.isEmpty()) {
            sender.sendMessage("§aNo pending reward claims.");
            sender.sendMessage("§8§m--------------------------------");
            return true;
        }

        sender.sendMessage("§7Pending claims: §e" + claims.size());

        for (DailyPlaytimeRewards.PendingClaim claim : claims) {
            sender.sendMessage(
                    "§f" + claim.getPlayerName()
                            + " §8(" + claim.getUuid() + ")"
            );
            sender.sendMessage(
                    "  §7Reward ID: §f" + claim.getRewardId()
            );
            sender.sendMessage(
                    "  §7Attempt recorded: "
                            + (claim.wasAttempted()
                            ? "§eYes — manual review required"
                            : "§aNo")
            );
        }

        sender.sendMessage("§8§m--------------------------------");
        sender.sendMessage(
                "§7Check the reward provider before resolving a claim."
        );
        return true;
    }

    // --------------------------------------------------
    // DEBUG TIME
    // --------------------------------------------------

    private boolean handleDebugTime(
            CommandSender sender,
            String[] args
    ) {
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            sender.sendMessage(
                    "§cYou don't have permission to use this command."
            );
            return true;
        }

        if (args.length != 3) {
            sender.sendMessage(
                    "§cUsage: /kzrewards debugtime <player> <yyyy-mm-dd>"
            );
            return true;
        }

        Plugin dependency =
                Bukkit.getPluginManager().getPlugin("KzDaily");

        if (!(dependency instanceof KzDailyPlugin dailyPlugin)
                || dailyPlugin.getApi() == null) {
            sender.sendMessage("§cKzDaily or its API is unavailable.");
            return true;
        }

        KzDailyAPI api = dailyPlugin.getApi();

        LocalDate date;

        try {
            date = LocalDate.parse(args[2]);
        } catch (DateTimeParseException exception) {
            sender.sendMessage(
                    "§cInvalid date. Use yyyy-mm-dd, for example 2026-10-22."
            );
            return true;
        }

        UUID playerId = findTrackedPlayer(api, args[1]);

        if (playerId == null) {
            sender.sendMessage(
                    "§cNo player named '" + args[1]
                            + "' was found in KzDaily's tracked records."
            );
            return true;
        }

        long seconds = api.getEligibleSeconds(playerId, date);
        long requiredSeconds = api.getRequiredDailySeconds();

        sender.sendMessage("§8§m--------------------------------");
        sender.sendMessage("§b§lKzDaily Playtime Diagnostic");
        sender.sendMessage(
                "§7Player: §f" + api.getLastKnownName(playerId)
        );
        sender.sendMessage("§7Date: §f" + date);
        sender.sendMessage(
                "§7Eligible time: §f" + seconds
                        + " seconds (" + formatTime(seconds) + ")"
        );
        sender.sendMessage(
                "§7Required: §f" + requiredSeconds
                        + " seconds (" + formatTime(requiredSeconds) + ")"
        );
        sender.sendMessage(
                seconds >= requiredSeconds
                        ? "§aDaily requirement: QUALIFIED"
                        : "§cDaily requirement: NOT QUALIFIED"
        );
        sender.sendMessage("§8§m--------------------------------");
        return true;
    }

    // --------------------------------------------------
    // TAB COMPLETION
    // --------------------------------------------------

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
    ) {
        if (!command.getName().equalsIgnoreCase("kzrewards")) {
            return List.of();
        }

        List<String> suggestions = new ArrayList<>();

        if (args.length == 1) {
            suggestions.add("help");
            suggestions.add("info");
            suggestions.add("version");
            suggestions.add("status");
            suggestions.add("streak");
            suggestions.add("rewards");
            suggestions.add("claim");
            suggestions.add("refer");

            if (sender.hasPermission(ADMIN_PERMISSION)) {
                suggestions.add("reload");
                suggestions.add("debugtime");
                suggestions.add("pending");
            }

            return filterPrefix(suggestions, args[0]);
        }

        if (args.length == 2
                && args[0].equalsIgnoreCase("streak")
                && sender.hasPermission(ADMIN_PERMISSION)) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                suggestions.add(player.getName());
            }

            return filterPrefix(suggestions, args[1]);
        }

        if (args.length == 2
        && args[0].equalsIgnoreCase("refer")) {
    for (Player player : Bukkit.getOnlinePlayers()) {
        suggestions.add(player.getName());
    }

    return filterPrefix(suggestions, args[1]);
}

        if (args.length == 2
                && args[0].equalsIgnoreCase("debugtime")
                && sender.hasPermission(ADMIN_PERMISSION)) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                suggestions.add(player.getName());
            }

            return filterPrefix(suggestions, args[1]);
        }

        if (args.length == 3
                && args[0].equalsIgnoreCase("debugtime")
                && sender.hasPermission(ADMIN_PERMISSION)) {
            suggestions.add(LocalDate.now().toString());
            return filterPrefix(suggestions, args[2]);
        }

        return List.of();
    }

    // --------------------------------------------------
    // HELPERS
    // --------------------------------------------------

    private UUID findTrackedPlayer(KzDailyAPI api, String playerName) {
        Player onlinePlayer = Bukkit.getPlayerExact(playerName);

        if (onlinePlayer != null) {
            return onlinePlayer.getUniqueId();
        }

        for (UUID uuid : api.getTrackedPlayers()) {
            String knownName = api.getLastKnownName(uuid);

            if (knownName != null
                    && knownName.equalsIgnoreCase(playerName)) {
                return uuid;
            }
        }

        return null;
    }

    private int getDailyRequirementMinutes() {
        return (int) Math.max(1L, dailyPlaytimeRewards.getDailyRequirementSeconds() / 60L);
    }

    private String formatTime(long seconds) {
        long hours = seconds / 3600;
        long minutes = (seconds % 3600) / 60;
        long remainingSeconds = seconds % 60;

        if (hours > 0) {
            return hours + "h " + minutes + "m "
                    + remainingSeconds + "s";
        }

        return minutes + "m " + remainingSeconds + "s";
    }

    private List<String> filterPrefix(
            List<String> options,
            String input
    ) {
        String prefix = input.toLowerCase(Locale.ROOT);

        return options.stream()
                .filter(option ->
                        option.toLowerCase(Locale.ROOT).startsWith(prefix))
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
    }
}
