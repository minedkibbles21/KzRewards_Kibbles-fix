package com.kzrewards.model;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public record RewardDefinition(
        int milestone,
        String name,
        List<String> commands,
        String message,
        String broadcast,
        boolean requireOnline,
        boolean countAsSeasonalKey
) {

    public RewardDefinition {
        name = (name == null || name.isBlank()) ? "Milestone " + milestone : name;
        commands = commands == null ? List.of() : List.copyOf(commands);
        message = message == null ? "" : message;
        broadcast = broadcast == null ? "" : broadcast;
    }

    public List<String> renderCommands(UUID uuid, String playerName, int streakOrReferrals, boolean isReferral) {
        List<String> rendered = new ArrayList<>(commands.size());
        for (String cmd : commands) {
            if (cmd != null && !cmd.isBlank()) {
                rendered.add(formatText(cmd, uuid, playerName, streakOrReferrals, isReferral));
            }
        }
        return rendered;
    }

    public String renderMessage(UUID uuid, String playerName, int streakOrReferrals, boolean isReferral, String fallback) {
        String template = message.isBlank() ? (fallback == null ? "" : fallback) : message;
        if (template.isBlank()) {
            return "";
        }
        return formatText(template, uuid, playerName, streakOrReferrals, isReferral);
    }

    public String renderBroadcast(UUID uuid, String playerName, int streakOrReferrals, boolean isReferral) {
        if (broadcast.isBlank()) {
            return "";
        }
        return formatText(broadcast, uuid, playerName, streakOrReferrals, isReferral);
    }

    private String formatText(String text, UUID uuid, String playerName, int value, boolean isReferral) {
        String out = text
                .replace("{player}", playerName)
                .replace("{uuid}", uuid.toString())
                .replace("{reward}", name);
        if (isReferral) {
            out = out.replace("{referrals}", String.valueOf(value));
        } else {
            out = out.replace("{day}", String.valueOf(milestone))
                    .replace("{streak}", String.valueOf(value));
        }
        return out;
    }
}
