package me.usainsrht.basiceconomy.impl.integration;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.usainsrht.basiceconomy.api.Account;
import me.usainsrht.basiceconomy.api.Currency;
import me.usainsrht.basiceconomy.impl.account.AccountManagerImpl;
import me.usainsrht.connect.api.UpexerConnectAPI;
import me.usainsrht.connect.api.data.DataException;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Reports currencies, single balances and the baltop to UpexerConnect (website data).
 * Only this class touches the UpexerConnect API, so BasicEconomy loads without it.
 * <p>
 * Providers run on a website worker thread, never the main thread. They only use thread-safe state:
 * the config-backed currency list, the baltop cache, {@code Bukkit.getOfflinePlayer(UUID)} and
 * {@code Bukkit.getOfflinePlayerIfCached(String)} (cache lookups, no network), and the account
 * futures, which are awaited with a timeout.
 */
public final class UpexerConnectHook {

    private static final long TIMEOUT_SECONDS = 4;

    private UpexerConnectHook() {}

    /** @return true if every id was registered; false if UpexerConnect refused one (all are then unregistered). */
    public static boolean register(Plugin plugin, AccountManagerImpl accounts) {
        UpexerConnectAPI api = UpexerConnectAPI.get();
        String owner = plugin.getName();
        try {
            api.registerData(owner, "economy.currencies", "Currencies of the economy", List.of(), 300, q -> {
                Currency def = accounts.getDefaultCurrency();
                JsonArray out = new JsonArray();
                for (Currency c : accounts.getCurrencies()) {
                    JsonObject o = new JsonObject();
                    o.addProperty("name", c.name());
                    o.addProperty("displayName", plain(c.displayName()));
                    o.addProperty("symbol", plain(c.symbol()));
                    o.addProperty("baltopEnabled", c.baltopEnabled());
                    o.addProperty("payEnabled", c.payEnabled());
                    o.addProperty("default", c.equals(def));
                    out.add(o);
                }
                return out;
            });

            api.registerData(owner, "economy.balance", "Balance of one player (uuid or name)",
                    List.of("player", "currency"), 15, q -> {
                        Currency currency = currency(accounts, q.string("currency"));
                        OfflinePlayer p = player(q.require("player"));
                        Account account = await(accounts.getAccount(p.getUniqueId()));
                        if (account == null) {
                            throw DataException.notFound("That player has no account");
                        }
                        JsonObject o = new JsonObject();
                        o.addProperty("uuid", p.getUniqueId().toString());
                        o.addProperty("name", p.getName());
                        o.addProperty("currency", currency.name());
                        o.addProperty("balance", account.getBalance(currency));
                        return o;
                    });

            api.registerData(owner, "economy.baltop", "Richest players (hidden players excluded)",
                    List.of("limit", "currency"), 60, q -> {
                        Currency currency = currency(accounts, q.string("currency"));
                        if (!currency.baltopEnabled()) {
                            throw DataException.unavailable("Baltop is disabled for " + currency.name());
                        }
                        int limit = q.integer("limit", 10, 1, 100);
                        JsonArray entries = new JsonArray();
                        List<AccountManagerImpl.BaltopEntry> cached = accounts.getCachedBaltop(currency);
                        if (cached != null) {
                            int rank = 1;
                            for (AccountManagerImpl.BaltopEntry e : cached) {
                                if (rank > limit) break;
                                JsonObject o = entry(rank++, e.getUuid(), e.getRawName(), e.getBalance());
                                o.addProperty("displayName", plain(e.getPlayerDisplay()));
                                entries.add(o);
                            }
                        } else {
                            List<Map.Entry<UUID, BigDecimal>> top = await(accounts.getTopAccounts(currency, limit));
                            int rank = 1;
                            for (Map.Entry<UUID, BigDecimal> e : top) {
                                entries.add(entry(rank++, e.getKey(), Bukkit.getOfflinePlayer(e.getKey()).getName(), e.getValue()));
                            }
                        }
                        JsonObject out = new JsonObject();
                        out.addProperty("currency", currency.name());
                        out.add("entries", entries);
                        return out;
                    });
            return true;
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("UpexerConnect refused an economy data id (" + e.getMessage()
                    + "). Another plugin has already registered it, so economy data is not available on the website.");
            api.unregisterAllData(owner);
            return false;
        }
    }

    public static void unregister(Plugin plugin) {
        UpexerConnectAPI.get().unregisterAllData(plugin.getName());
    }

    private static JsonObject entry(int rank, UUID uuid, String name, BigDecimal balance) {
        JsonObject o = new JsonObject();
        o.addProperty("rank", rank);
        o.addProperty("uuid", uuid.toString());
        o.addProperty("name", name != null ? name : "Unknown");
        o.addProperty("balance", balance);
        return o;
    }

    private static Currency currency(AccountManagerImpl accounts, String name) throws DataException {
        Currency c = name == null ? accounts.getDefaultCurrency() : accounts.getCurrency(name);
        if (c == null) {
            throw DataException.notFound("Unknown currency '" + name + "'");
        }
        return c;
    }

    /** A UUID, or the name of a player that has joined before. */
    private static OfflinePlayer player(String v) throws DataException {
        if (v.matches("^\\p{XDigit}{8}-?\\p{XDigit}{4}-?\\p{XDigit}{4}-?\\p{XDigit}{4}-?\\p{XDigit}{12}$")) {
            String dashed = v.contains("-") ? v : v.replaceFirst(
                    "(\\p{XDigit}{8})(\\p{XDigit}{4})(\\p{XDigit}{4})(\\p{XDigit}{4})(\\p{XDigit}{12})", "$1-$2-$3-$4-$5");
            return Bukkit.getOfflinePlayer(UUID.fromString(dashed));
        }
        OfflinePlayer p = Bukkit.getOfflinePlayerIfCached(v);
        if (p == null) {
            throw DataException.notFound("Unknown player '" + v + "'");
        }
        return p;
    }

    private static String plain(Component c) {
        return c == null ? "" : PlainTextComponentSerializer.plainText().serialize(c);
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        try {
            return future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw DataException.unavailable("BasicEconomy did not answer in time");
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception ex ? ex : e;
        }
    }
}
