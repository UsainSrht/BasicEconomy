package me.usainsrht.basiceconomy.impl.integration;

import me.usainsrht.basiceconomy.api.Currency;
import me.usainsrht.basiceconomy.impl.account.AccountManagerImpl.BaltopEntry;
import me.usainsrht.basiceconomy.impl.config.ConfigManager;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.matcher.NodeMatcher;
import net.luckperms.api.node.types.InheritanceNode;
import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Keeps LuckPerms group membership in sync with baltop positions.
 * <p>
 * Groups are never created here; they must exist in LuckPerms. Only players whose
 * membership actually changes are touched.
 */
public class LuckPermsBaltopGroups {

    public record Rule(int min, int max, String group) {
        public boolean contains(int position) {
            return position >= min && position <= max;
        }
    }

    private final ConfigManager config;
    private final Logger logger;
    private final LuckPerms luckPerms;

    private volatile List<Rule> rules = List.of();
    /** group -> players this plugin believes are currently in it (lazy-loaded from LuckPerms). */
    private final Map<String, Set<UUID>> assigned = new ConcurrentHashMap<>();
    private final Set<String> warnedMissing = ConcurrentHashMap.newKeySet();
    private CompletableFuture<Void> tail = CompletableFuture.completedFuture(null);

    public LuckPermsBaltopGroups(ConfigManager config, Logger logger) {
        this.config = config;
        this.logger = logger;
        this.luckPerms = LuckPermsProvider.get();
        reload();
    }

    public void reload() {
        this.rules = parseRules(config.getBaltopGroupsSection(), logger);
        this.warnedMissing.clear();
    }

    public boolean hasRules() {
        return !rules.isEmpty();
    }

    /** Parses keys like "1" or "2-10" mapped to group names. */
    public static List<Rule> parseRules(ConfigurationSection section, Logger logger) {
        List<Rule> result = new ArrayList<>();
        if (section == null) {
            return result;
        }
        for (String key : section.getKeys(false)) {
            String group = section.getString(key);
            if (group == null || group.isBlank()) {
                logger.warning("baltop-groups: entry '" + key + "' has no group name, ignoring.");
                continue;
            }
            try {
                String k = key.trim();
                int dash = k.indexOf('-');
                int min;
                int max;
                if (dash > 0) {
                    min = Integer.parseInt(k.substring(0, dash).trim());
                    max = Integer.parseInt(k.substring(dash + 1).trim());
                } else {
                    min = Integer.parseInt(k);
                    max = min;
                }
                if (min < 1 || max < min) {
                    throw new NumberFormatException("invalid range");
                }
                result.add(new Rule(min, max, group.trim().toLowerCase(Locale.ROOT)));
            } catch (NumberFormatException e) {
                logger.warning("baltop-groups: invalid range '" + key + "' (use e.g. '1' or '2-10'), ignoring.");
            }
        }
        return result;
    }

    /** Called whenever a currency's baltop cache is rebuilt. */
    public void handleBaltopUpdate(Currency currency, List<BaltopEntry> entries) {
        if (rules.isEmpty() || currency == null) {
            return;
        }
        String target = config.getBaltopGroupsCurrency();
        Currency targetCurrency = target.isBlank() ? config.getDefaultCurrency() : config.getCurrencies().get(target.toLowerCase(Locale.ROOT));
        if (targetCurrency == null || !targetCurrency.name().equalsIgnoreCase(currency.name())) {
            return;
        }

        List<Rule> snapshot = rules;
        List<UUID> ranking = new ArrayList<>(entries.size());
        for (BaltopEntry e : entries) {
            ranking.add(e.getUuid());
        }

        synchronized (this) {
            tail = tail.thenCompose(v -> sync(snapshot, ranking))
                    .exceptionally(ex -> {
                        logger.warning("Failed to sync LuckPerms baltop groups: " + ex);
                        return null;
                    });
        }
    }

    private CompletableFuture<Void> sync(List<Rule> snapshot, List<UUID> ranking) {
        Map<String, Set<UUID>> desired = new HashMap<>();
        for (Rule rule : snapshot) {
            Set<UUID> set = desired.computeIfAbsent(rule.group(), g -> new HashSet<>());
            for (int pos = rule.min(); pos <= rule.max() && pos <= ranking.size(); pos++) {
                set.add(ranking.get(pos - 1));
            }
        }

        List<CompletableFuture<Void>> all = new ArrayList<>();
        for (Map.Entry<String, Set<UUID>> e : desired.entrySet()) {
            all.add(syncGroup(e.getKey(), e.getValue()));
        }
        return CompletableFuture.allOf(all.toArray(new CompletableFuture[0]));
    }

    private CompletableFuture<Void> syncGroup(String groupName, Set<UUID> wanted) {
        return luckPerms.getGroupManager().loadGroup(groupName).thenCompose(opt -> {
            if (opt.isEmpty()) {
                if (warnedMissing.add(groupName)) {
                    logger.warning("LuckPerms group '" + groupName + "' (baltop-groups) does not exist. "
                            + "Create it manually, e.g. /lp creategroup " + groupName);
                }
                return CompletableFuture.completedFuture(null);
            }
            warnedMissing.remove(groupName);

            return loadAssigned(groupName).thenCompose(current -> {
                InheritanceNode node = InheritanceNode.builder(groupName).build();
                List<CompletableFuture<Void>> ops = new ArrayList<>();

                for (UUID uuid : new HashSet<>(current)) {
                    if (!wanted.contains(uuid)) {
                        ops.add(luckPerms.getUserManager().modifyUser(uuid, user -> user.data().remove(node))
                                .thenRun(() -> current.remove(uuid))
                                .exceptionally(ex -> {
                                    logger.warning("Failed to remove " + uuid + " from group " + groupName + ": " + ex);
                                    return null;
                                }));
                    }
                }
                for (UUID uuid : wanted) {
                    if (!current.contains(uuid)) {
                        ops.add(luckPerms.getUserManager().modifyUser(uuid, user -> user.data().add(node))
                                .thenRun(() -> current.add(uuid))
                                .exceptionally(ex -> {
                                    logger.warning("Failed to add " + uuid + " to group " + groupName + ": " + ex);
                                    return null;
                                }));
                    }
                }
                return CompletableFuture.allOf(ops.toArray(new CompletableFuture[0]));
            });
        });
    }

    /** On first use per group, reads who is already in it from LuckPerms so stale members get cleaned up after restarts. */
    private CompletableFuture<Set<UUID>> loadAssigned(String groupName) {
        Set<UUID> existing = assigned.get(groupName);
        if (existing != null) {
            return CompletableFuture.completedFuture(existing);
        }
        InheritanceNode node = InheritanceNode.builder(groupName).build();
        return luckPerms.getUserManager().<Node>searchAll(NodeMatcher.key(node)).thenApply(found -> {
            Set<UUID> set = ConcurrentHashMap.newKeySet();
            set.addAll(found.keySet());
            assigned.put(groupName, set);
            return set;
        });
    }
}
