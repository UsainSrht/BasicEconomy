package me.usainsrht.basiceconomy.impl.integration;

import me.usainsrht.scchat.SCChat;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.CompletableFuture;

public class SCChatHook {

    public static boolean isAvailable() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("SCChat");
        return plugin != null && plugin.isEnabled();
    }

    public static void refreshAvailability() {
        // dynamic check via isAvailable()
    }

    /**
     * Asynchronously fetches the SCChat display name for any player (online or offline).
     * Returns a future that completes with the Component, or null if SCChat is
     * unavailable or an error occurs.
     */
    public static CompletableFuture<Component> getDisplayNameAsync(OfflinePlayer player) {
        if (player == null) {
            return CompletableFuture.completedFuture(null);
        }
        if (!isAvailable()) {
            return CompletableFuture.completedFuture(null);
        }
        return attempt(player, 1);
    }

    private static final int MAX_ATTEMPTS = 3;
    private static final long TIMEOUT_SECONDS = 5;

    private static CompletableFuture<Component> attempt(OfflinePlayer player, int attempt) {
        String name = player.getName() != null ? player.getName() : player.getUniqueId().toString();
        CompletableFuture<Component> call;
        try {
            call = SCChat.getInstance().getChatManager().getDisplayName(player)
                    .orTimeout(TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Throwable e) {
            call = CompletableFuture.failedFuture(e);
        }
        return call.handle((comp, ex) -> {
            if (ex == null && comp != null) {
                return CompletableFuture.completedFuture(comp);
            }
            if (attempt < MAX_ATTEMPTS) {
                return attempt(player, attempt + 1);
            }
            if (ex != null) {
                Bukkit.getLogger().warning("[BasicEconomy Debug] SCChat getDisplayName failed for " + name + " after " + attempt + " attempts: " + ex.getClass().getSimpleName() + (ex.getMessage() != null ? " (" + ex.getMessage() + ")" : ""));
            }
            return CompletableFuture.<Component>completedFuture(null);
        }).thenCompose(f -> f);
    }
}

