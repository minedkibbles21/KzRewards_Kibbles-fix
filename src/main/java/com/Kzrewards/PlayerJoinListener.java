package com.kzrewards;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

public final class PlayerJoinListener implements Listener {

    private final DailyPlaytimeRewards dailyPlaytimeRewards;

    public PlayerJoinListener(DailyPlaytimeRewards dailyPlaytimeRewards) {
        this.dailyPlaytimeRewards = dailyPlaytimeRewards;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        dailyPlaytimeRewards.deliverQueuedRewards(event.getPlayer());
    }
}
