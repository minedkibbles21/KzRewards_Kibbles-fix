
package com.kzrewards;

import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import com.kzrewards.placeholder.KzRewardsExpansion;

public final class KzRewardsPlugin extends JavaPlugin {

    private DailyPlaytimeRewards dailyPlaytimeRewards;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        printStartupBanner();

        // Start the daily playtime reward system.
        dailyPlaytimeRewards = new DailyPlaytimeRewards(this);
        dailyPlaytimeRewards.start();

        if (getServer().getPluginManager().getPlugin("PlaceholderAPI") != null) {
    new KzRewardsExpansion(this, dailyPlaytimeRewards).register();
    getLogger().info("KzRewards PlaceholderAPI expansion registered.");
} else {
    getLogger().info("PlaceholderAPI not found. Placeholders are disabled.");
}

        // Register join listener for online-only queued rewards and referral milestone listener.
        if (dailyPlaytimeRewards.isDataLoaded()) {
            getServer().getPluginManager().registerEvents(
                    new PlayerJoinListener(dailyPlaytimeRewards),
                    this
            );
        }

        if (getServer().getPluginManager().getPlugin("KibbelsReferals") != null) {
            if (dailyPlaytimeRewards.isDataLoaded()) {
                getServer().getPluginManager().registerEvents(
                        new ReferralMilestoneListener(
                                this,
                                dailyPlaytimeRewards.getRewardsData(),
                                dailyPlaytimeRewards.getStorage(),
                                dailyPlaytimeRewards.getRewardService(),
                                dailyPlaytimeRewards::getRewardConfig
                        ),
                        this
                );

                getLogger().info(
                        "KibbelsReferals referral milestone listener registered."
                );
            } else {
                getLogger().severe(
                        "Referral rewards were not registered because player "
                                + "data failed to load. Existing data will be protected."
                );
            }
        } else {
            getLogger().info(
                    "KibbelsReferals is not installed; referral milestone rewards "
                            + "are disabled."
            );
        }

        // Register command handling separately from the main class.
        PluginCommand command = getCommand("kzrewards");

        if (command == null) {
            getLogger().severe(
                    "The kzrewards command is missing from plugin.yml!"
            );
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        KzRewardsCommands commands =
                new KzRewardsCommands(this, dailyPlaytimeRewards);

        command.setExecutor(commands);
        command.setTabCompleter(commands);

        getLogger().info("KzRewards has been enabled.");
    }

    @Override
    public void onDisable() {
        if (dailyPlaytimeRewards != null) {
            dailyPlaytimeRewards.shutdown();
        }

        getLogger().info("KzRewards has been disabled.");
    }

    private void printStartupBanner() {
        String version = getPluginMeta().getVersion();
        String server = Bukkit.getName();

        String[] banner = {
                "",
                "§8§m+--------------------------------------------------+",
                "§8§m|                                                  |",
                "§8§m|       §b§lK Z §3§lR E W A R D S§8§m                         |",
                "§8§m|          §7Daily Playtime & Streak Rewards        §8§m|",
                "§8§m|                                                  |",
                "§8§m+--------------------------------------------------+",
                "§8  » §7Version: §b" + version,
                "§8  » §7Platform: §b" + server,
                "§8  » §7Status: §aEnabled",
                "§8§m+--------------------------------------------------+",
                ""
        };

        for (String line : banner) {
            Bukkit.getConsoleSender().sendMessage(line);
        }
    }
}
