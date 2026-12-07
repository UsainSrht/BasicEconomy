package me.usainsrht.basiceconomy.impl.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import me.usainsrht.basiceconomy.api.Currency;
import me.usainsrht.basiceconomy.impl.account.AccountManagerImpl;
import me.usainsrht.basiceconomy.impl.config.ConfigManager;
import me.usainsrht.basiceconomy.impl.util.PlayerFormatter;
import me.usainsrht.basiceconomy.api.transaction.TransactionRecord;
import me.usainsrht.basiceconomy.api.transaction.TransactionType;
import me.usainsrht.basiceconomy.impl.BasicEconomyPlugin;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;

public class PayCommand {

    private final JavaPlugin plugin;
    private final AccountManagerImpl accountManager;
    private final ConfigManager config;
    private final PlayerFormatter playerFormatter;
    private final PaymentHistoryCommand historyCommand;

    public PayCommand(JavaPlugin plugin, AccountManagerImpl accountManager, ConfigManager config, PlayerFormatter playerFormatter) {
        this(plugin, accountManager, config, playerFormatter, null);
    }

    public PayCommand(JavaPlugin plugin, AccountManagerImpl accountManager, ConfigManager config, PlayerFormatter playerFormatter, PaymentHistoryCommand historyCommand) {
        this.plugin = plugin;
        this.accountManager = accountManager;
        this.config = config;
        this.playerFormatter = playerFormatter;
        this.historyCommand = historyCommand;
    }

    public LiteralArgumentBuilder<CommandSourceStack> build(String name) {
        return buildSubcommand(name, config.getCommandPermission("pay"));
    }

    public LiteralArgumentBuilder<CommandSourceStack> buildSubcommand(String name, String permission) {
        LiteralArgumentBuilder<CommandSourceStack> cmd = CommandHelper.literal(name)
                .requires(src -> src.getSender().hasPermission(permission));

        boolean singleCurrency = config.getCurrencies().size() <= 1;

        RequiredArgumentBuilder<CommandSourceStack, String> targetNode = Commands.argument("target", StringArgumentType.word())
                .suggests((ctx, builder) -> CommandHelper.suggestPlayers(ctx.getSource().getSender(), accountManager, builder, false));

        RequiredArgumentBuilder<CommandSourceStack, Double> amountNode = Commands.argument("amount", DoubleArgumentType.doubleArg(0.01));
        amountNode.executes(ctx -> execute(ctx, null));

        if (!singleCurrency) {
            amountNode.then(Commands.argument("currency", StringArgumentType.word())
                    .suggests((ctx, builder) -> CommandHelper.suggestCurrencies(config, builder))
                    .executes(ctx -> execute(ctx, StringArgumentType.getString(ctx, "currency"))));
        }

        targetNode.then(amountNode);
        cmd.then(targetNode);

        if (historyCommand != null && config.isHistoryEnabled()) {
            for (String hName : config.getSubcommandNamesWithAliases("pay", "history")) {
                cmd.then(historyCommand.buildPayHistorySubcommand(hName, config.getPayHistoryPermission()));
            }
        }

        return cmd;
    }

    private int execute(CommandContext<CommandSourceStack> ctx, String currName) {
        CommandSender rawSender = ctx.getSource().getSender();
        if (!(rawSender instanceof Player sender)) {
            rawSender.sendMessage(config.getMessage(rawSender, "player_only"));
            return 0;
        }

        Currency currency = currName != null ? accountManager.getCurrency(currName) : accountManager.getDefaultCurrency();
        if (currency == null) {
            sender.sendMessage(config.getMessage(sender, "currency_not_found", "currency", currName != null ? currName : ""));
            return 0;
        }

        if (!currency.payEnabled()) {
            sender.sendMessage(config.getMessage(sender, "pay_disabled", "currency", currency));
            return 0;
        }

        String targetName = StringArgumentType.getString(ctx, "target");
        double amount = DoubleArgumentType.getDouble(ctx, "amount");
        BigDecimal bdAmount = BigDecimal.valueOf(amount);

        boolean hasOfflinePay = sender.hasPermission(config.getPayOfflinePermission())
                || sender.hasPermission(config.getOthersOfflinePermission());

        CommandHelper.resolvePlayerAsync(sender, targetName, hasOfflinePay).thenAccept(target -> {
            if (target == null) {
                Bukkit.getGlobalRegionScheduler().run(plugin, task ->
                        sender.sendMessage(config.getMessage(sender, "player_not_found", "player", targetName)));
                return;
            }

            if (sender.getUniqueId().equals(target.getUniqueId())) {
                playerFormatter.formatPlayerAsync(target)
                        .exceptionally(ex -> Component.text(target.getName() != null ? target.getName() : targetName))
                        .thenAccept(display -> Bukkit.getGlobalRegionScheduler().run(plugin, task ->
                                sender.sendMessage(config.getMessage(sender, "cannot_pay_self",
                                        "player", display,
                                        "currency", currency))));
                return;
            }

            accountManager.getAccount(sender.getUniqueId()).thenAccept(senderAcc -> {
                if (senderAcc.getBalance(currency).compareTo(bdAmount) < 0) {
                    Bukkit.getGlobalRegionScheduler().run(plugin, task ->
                            sender.sendMessage(config.getMessage(sender, "not_enough_money",
                                    "amount", currency.format(bdAmount),
                                    "balance", currency.format(senderAcc.getBalance(currency)),
                                    "currency", currency)));
                    return;
                }

                senderAcc.removeBalance(currency, bdAmount).thenAccept(removed -> {
                    if (!removed) {
                        Bukkit.getGlobalRegionScheduler().run(plugin, task ->
                                sender.sendMessage(config.getMessage(sender, "invalid_amount",
                                        "amount", currency.format(bdAmount),
                                        "currency", currency)));
                        return;
                    }

                    accountManager.getAccount(target.getUniqueId()).thenAccept(targetAcc -> {
                        targetAcc.addBalance(currency, bdAmount).thenAccept(added -> {
                            if (added) {
                                if (plugin instanceof BasicEconomyPlugin bePlugin && bePlugin.getTransactionManager() != null) {
                                    TransactionRecord record = new TransactionRecord(
                                            0,
                                            System.currentTimeMillis(),
                                            sender.getUniqueId(),
                                            sender.getName(),
                                            target.getUniqueId(),
                                            target.getName() != null ? target.getName() : targetName,
                                            currency.name(),
                                            bdAmount,
                                            TransactionType.PAY,
                                            config.getServerId()
                                    );
                                    bePlugin.getTransactionManager().record(record);
                                }

                                CompletableFuture<Component> targetDisplayFuture = playerFormatter.formatPlayerAsync(target);
                                CompletableFuture<Component> senderDisplayFuture = playerFormatter.formatPlayerAsync(sender);
                                targetDisplayFuture.thenCombine(senderDisplayFuture, (targetDisplay, senderDisplay) -> {
                                    Bukkit.getGlobalRegionScheduler().run(plugin, task -> {
                                        sender.sendMessage(config.getMessage(sender, "pay_success",
                                                "player", targetDisplay,
                                                "amount", currency.format(bdAmount),
                                                "currency", currency));
                                        Player onlineTarget = target instanceof Player p ? p : (target.isOnline() ? target.getPlayer() : Bukkit.getPlayer(target.getUniqueId()));
                                        if (onlineTarget != null && onlineTarget.isOnline()) {
                                            onlineTarget.sendMessage(config.getMessage(onlineTarget, "pay_received",
                                                    "player", senderDisplay,
                                                    "amount", currency.format(bdAmount),
                                                    "currency", currency));
                                        }
                                    });
                                    return null;
                                }).exceptionally(ex -> {
                                    plugin.getLogger().warning("Failed to format players for pay message: " + ex.getMessage());
                                    Bukkit.getGlobalRegionScheduler().run(plugin, task -> {
                                        sender.sendMessage(config.getMessage(sender, "pay_success",
                                                "player", Component.text(target.getName() != null ? target.getName() : "Unknown"),
                                                "amount", currency.format(bdAmount),
                                                "currency", currency));
                                        Player onlineTarget = target instanceof Player p ? p : (target.isOnline() ? target.getPlayer() : Bukkit.getPlayer(target.getUniqueId()));
                                        if (onlineTarget != null && onlineTarget.isOnline()) {
                                            onlineTarget.sendMessage(config.getMessage(onlineTarget, "pay_received",
                                                    "player", Component.text(sender.getName()),
                                                    "amount", currency.format(bdAmount),
                                                    "currency", currency));
                                        }
                                    });
                                    return null;
                                });
                            } else {
                                senderAcc.addBalance(currency, bdAmount);
                                Bukkit.getGlobalRegionScheduler().run(plugin, task ->
                                        sender.sendMessage(config.getMessage(sender, "invalid_amount",
                                                "amount", currency.format(bdAmount),
                                                "currency", currency)));
                            }
                        }).exceptionally(ex -> {
                            plugin.getLogger().severe("Error adding balance during pay: " + ex.getMessage());
                            senderAcc.addBalance(currency, bdAmount);
                            Bukkit.getGlobalRegionScheduler().run(plugin, task ->
                                    sender.sendMessage(config.getMessage(sender, "invalid_amount",
                                            "amount", currency.format(bdAmount),
                                            "currency", currency)));
                            return null;
                        });
                    }).exceptionally(ex -> {
                        plugin.getLogger().severe("Error loading target account during pay: " + ex.getMessage());
                        senderAcc.addBalance(currency, bdAmount);
                        Bukkit.getGlobalRegionScheduler().run(plugin, task ->
                                sender.sendMessage(config.getMessage(sender, "invalid_amount",
                                        "amount", currency.format(bdAmount),
                                        "currency", currency)));
                        return null;
                    });
                });
            });
        });

        return Command.SINGLE_SUCCESS;
    }
}
