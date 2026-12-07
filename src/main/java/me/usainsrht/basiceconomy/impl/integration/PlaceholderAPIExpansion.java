package me.usainsrht.basiceconomy.impl.integration;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import me.usainsrht.basiceconomy.api.Account;
import me.usainsrht.basiceconomy.api.Currency;
import me.usainsrht.basiceconomy.impl.BasicEconomyPlugin;
import me.usainsrht.basiceconomy.impl.account.AccountManagerImpl;
import me.usainsrht.basiceconomy.impl.config.ConfigManager;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/**
 * PlaceholderAPI expansion, identifier: {@code basiceconomy}.
 *
 * <p>{@code <currency>} is optional everywhere and defaults to the default currency.
 * Example outputs assume the default config (coins = "#,##0.00", gems = "#,##0").
 * Position N starts at 1. Invalid currency -> "Invalid Currency".
 *
 * <h3>Player placeholders (the player the placeholder is parsed for)</h3>
 * <pre>
 * %basiceconomy_balance%                    → 1,250.50
 * %basiceconomy_balance_gems%               → 35
 * %basiceconomy_position%                   → 3        (or baltop.out-of-range-position, e.g. 100+)
 * %basiceconomy_position_gems%              → 12
 * %basiceconomy_rank%                       → 3        (alias of position)
 * %basiceconomy_rank_gems%                  → 12
 * </pre>
 *
 * <h3>Baltop placeholders (cached; hidden players are skipped)</h3>
 * <pre>
 * %basiceconomy_baltop_1%                   → &lt;red&gt;[ADMIN]&lt;/red&gt; UsainSrht - 98,000.00   (display name + " - " + balance)
 * %basiceconomy_baltop_1_gems%              → &lt;red&gt;[ADMIN]&lt;/red&gt; UsainSrht - 1,200
 * %basiceconomy_baltop_name_1%              → &lt;red&gt;[ADMIN]&lt;/red&gt; UsainSrht   (display name as MiniMessage, e.g. for FancyHolograms)
 * %basiceconomy_baltop_name_1_gems%         → &lt;red&gt;[ADMIN]&lt;/red&gt; UsainSrht
 * %basiceconomy_baltop_legacyname_1%        → §c[ADMIN] §fUsainSrht   (display name as legacy § string, for scoreboards/tab/chat)
 * %basiceconomy_baltop_legacyname_1_gems%   → §c[ADMIN] §fUsainSrht
 * %basiceconomy_baltop_rawname_1%           → UsainSrht   (plain username)
 * %basiceconomy_baltop_rawname_1_gems%      → UsainSrht
 * %basiceconomy_baltop_balance_1%           → 98,000.00
 * %basiceconomy_baltop_balance_1_gems%      → 1,200
 * %basiceconomy_baltop_updated%             → 2026-12-07 14:30:00   (baltop.last-updated-format / -timezone; "never" before first calculation)
 * %basiceconomy_baltop_updated_gems%        → 2026-12-07 14:30:00
 * </pre>
 * Baltop placeholders return "Loading..." until the first calculation finishes, and "None" if the position is empty.
 */
public class PlaceholderAPIExpansion extends PlaceholderExpansion {

    private final BasicEconomyPlugin plugin;
    private final AccountManagerImpl accountManager;
    private final ConfigManager config;

    public PlaceholderAPIExpansion(BasicEconomyPlugin plugin, AccountManagerImpl accountManager, ConfigManager config) {
        this.plugin = plugin;
        this.accountManager = accountManager;
        this.config = config;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "basiceconomy";
    }

    @Override
    public @NotNull String getAuthor() {
        List<String> authors = plugin.getDescription().getAuthors();
        return (authors == null || authors.isEmpty()) ? "UsainSrht" : authors.get(0);
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true; // Needed since we register it internally
    }

    @Override
    public String onRequest(OfflinePlayer player, @NotNull String params) {
        String[] args = params.split("_");
        if (args.length < 1)
            return null;

        if (args[0].equalsIgnoreCase("balance")) {
            // Support:
            // %basiceconomy_balance%
            // %basiceconomy_balance_<currency>%
            Currency currency;
            if (args.length >= 2) {
                currency = accountManager.getCurrency(args[1]);
                if (currency == null) {
                    return "Invalid Currency";
                }
            } else {
                currency = accountManager.getDefaultCurrency();
                if (currency == null) {
                    return "Invalid Currency";
                }
            }

            if (player == null)
                return "";

            // Try to resolve using non-blocking getNow to see if it is cached.
            CompletableFuture<Account> future = accountManager.getAccount(player.getUniqueId());
            Account account = future.getNow(null);

            if (account == null) {
                // If not cached, return the start value instead of blocking the main thread.
                return currency.format(currency.startValue());
            }
            return currency.format(account.getBalance(currency));
        }

        if (args[0].equalsIgnoreCase("position") || args[0].equalsIgnoreCase("rank")) {
            // Support:
            // %basiceconomy_position%
            // %basiceconomy_position_<currency>%
            // %basiceconomy_rank%
            // %basiceconomy_rank_<currency>%
            if (player == null)
                return "";

            Currency currency;
            if (args.length >= 2) {
                currency = accountManager.getCurrency(args[1]);
                if (currency == null) {
                    return "Invalid Currency";
                }
            } else {
                currency = accountManager.getDefaultCurrency();
                if (currency == null) {
                    return "Invalid Currency";
                }
            }

            return accountManager.getPlayerPosition(player.getUniqueId(), currency);
        }

        if (args[0].equalsIgnoreCase("baltop")) {
            // Support:
            // %basiceconomy_baltop_<position>%
            // %basiceconomy_baltop_<position>_<currency>%
            // %basiceconomy_baltop_name_<position>%
            // %basiceconomy_baltop_name_<position>_<currency>%
            // %basiceconomy_baltop_balance_<position>%
            // %basiceconomy_baltop_balance_<position>_<currency>%
            
            // %basiceconomy_baltop_updated% / %basiceconomy_baltop_updated_<currency>%
            // -> time of the last baltop calculation (baltop.last-updated-format)
            if (args.length >= 2 && args[1].equalsIgnoreCase("updated")) {
                Currency updCurrency = args.length >= 3
                        ? accountManager.getCurrency(args[2])
                        : accountManager.getDefaultCurrency();
                if (updCurrency == null) {
                    return "Invalid Currency";
                }
                return config.formatBaltopUpdated(accountManager.getBaltopLastUpdated(updCurrency));
            }

            // Name variants (cached display name, works for offline players):
            //   name      -> MiniMessage string (for FancyHolograms and other MiniMessage consumers)
            //   legacyname-> legacy section-sign string (for scoreboards, tab, chat)
            //   rawname   -> plain username
            boolean hasType = args.length >= 2 && isBaltopType(args[1]);
            int typeOffset = hasType ? 1 : 0;
            int positionIdx = 1 + typeOffset;
            int currencyIdx = 2 + typeOffset;
            
            if (args.length <= positionIdx) {
                return null;
            }
            
            int position;
            try {
                position = Integer.parseInt(args[positionIdx]);
            } catch (NumberFormatException e) {
                return null;
            }

            Currency currency;
            if (args.length > currencyIdx) {
                currency = accountManager.getCurrency(args[currencyIdx]);
                if (currency == null) {
                    return "Invalid Currency";
                }
            } else {
                currency = accountManager.getDefaultCurrency();
                if (currency == null) {
                    return "Invalid Currency";
                }
            }

            try {
                // Since getTopAccounts returns a cached value if available, we can get it without lag.
                List<AccountManagerImpl.BaltopEntry> top = accountManager.getCachedBaltop(currency);
                if (top == null) {
                    return "Loading...";
                }
                if (position > top.size() || position < 1) {
                    return "None";
                }
                AccountManagerImpl.BaltopEntry entry = top.get(position - 1);

                String type = hasType ? args[1].toLowerCase() : "name";
                String balanceStr = currency.format(entry.getBalance());
                if (type.equals("balance")) {
                    return balanceStr;
                }

                String name = switch (type) {
                    case "rawname" -> entry.getRawName();
                    case "legacyname" -> LegacyComponentSerializer.legacySection().serialize(entry.getPlayerDisplay());
                    default -> MiniMessage.miniMessage().serialize(entry.getPlayerDisplay());
                };
                return hasType ? name : name + " - " + balanceStr;
            } catch (Exception e) {
                return "Error";
            }
        }

        return null;
    }

    private static boolean isBaltopType(String s) {
        return s.equalsIgnoreCase("name") || s.equalsIgnoreCase("balance")
                || s.equalsIgnoreCase("rawname") || s.equalsIgnoreCase("legacyname");
    }
}
