package de.coryson.enderchest;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Base64;
import java.util.stream.Collectors;

public class EnderchestMain extends JavaPlugin implements Listener, TabExecutor {

    private Connection connection;
    private final Map<UUID, Inventory> enderchestCache = new ConcurrentHashMap<>();
    private EnderchestBackup backupManager;
    private BukkitTask backupTask;
    private BukkitTask adminViewSyncTask;

    @Override
    public void onEnable() {
        enderchestCache.clear();

        if (!createDatabase()) {
            getLogger().warning("[Enderchest] Database corrupted! Attempting to restore last backup...");
            if (EnderchestBackup.restoreLatestBackup(new File(getDataFolder(), "enderchests.db"), getDataFolder())) {
                getLogger().info("[Enderchest] Backup successfully restored.");
                createDatabase();
            } else {
                getLogger().severe("[Enderchest] Failed to restore backup!");
                getServer().getPluginManager().disablePlugin(this);
                return;
            }
        }

        backupManager = new EnderchestBackup(this, new File(getDataFolder(), "enderchests.db"));
        Bukkit.getPluginManager().registerEvents(new EnderchestListener(this), this);
        Objects.requireNonNull(this.getCommand("enderchest")).setExecutor(this);
        Objects.requireNonNull(this.getCommand("enderchest")).setTabCompleter(this);

        backupTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this, () -> {
            backupManager.createBackup();
            backupManager.cleanOldBackups(7);
        }, 20L, 20L * 60L * 60L * 6L);

        adminViewSyncTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (UUID adminUUID : EnderchestListener.activeAdminViews.keySet()) {
                Player admin = Bukkit.getPlayer(adminUUID);
                if (admin != null && admin.isOnline()) {
                    EnderchestListener.AdminView view = EnderchestListener.activeAdminViews.get(adminUUID);
                    Inventory realInventory = enderchestCache.get(view.targetUUID());
                    if (realInventory != null) {
                        view.adminInventory().setContents(realInventory.getContents());
                    }
                }
            }
        }, 20L, 40L);
    }

    @Override
    public void onDisable() {
        if (backupTask != null) backupTask.cancel();
        if (adminViewSyncTask != null) adminViewSyncTask.cancel();
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException e) {
                e.printStackTrace();
            }
        }
        enderchestCache.clear();
    }

    private boolean createDatabase() {
        try {
            File dbFile = new File(getDataFolder(), "enderchests.db");
            if (!dbFile.getParentFile().exists()) dbFile.getParentFile().mkdirs();

            connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getPath());
            try (Statement stmt = connection.createStatement()) {
                stmt.executeUpdate("CREATE TABLE IF NOT EXISTS enderchests (uuid TEXT PRIMARY KEY, items TEXT)");
            }
            return true;
        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    public void saveEnderchest(UUID uuid, Inventory inv) {
        CompletableFuture.runAsync(() -> {
            try (PreparedStatement stmt = connection.prepareStatement("REPLACE INTO enderchests (uuid, items) VALUES (?, ?)")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, encodeInventory(inv));
                stmt.executeUpdate();
            } catch (SQLException e) {
                e.printStackTrace();
            }
        });
    }

    public void loadEnderchest(UUID uuid, boolean adminView, EnderchestCallback<Inventory> callback) {
        CompletableFuture.runAsync(() -> {
            try (PreparedStatement stmt = connection.prepareStatement("SELECT items FROM enderchests WHERE uuid = ?")) {
                stmt.setString(1, uuid.toString());
                ResultSet rs = stmt.executeQuery();

                Inventory inv = enderchestCache.computeIfAbsent(uuid, id -> Bukkit.createInventory(null, 54, Component.text("Endertruhe").color(NamedTextColor.DARK_PURPLE)));

                if (rs.next()) {
                    decodeInventory(rs.getString("items"), inv);
                }

                callback.call(inv);
            } catch (SQLException e) {
                e.printStackTrace();
            }
        });
    }

    private String encodeInventory(Inventory inv) {
        List<String> items = new ArrayList<>();
        for (ItemStack item : inv.getContents()) {
            if (item != null) {
                items.add(Base64.getEncoder().encodeToString(item.serializeAsBytes()));
            } else {
                items.add("");
            }
        }
        return String.join(";", items);
    }

    private void decodeInventory(String data, Inventory inv) {
        String[] items = data.split(";");
        ItemStack[] content = new ItemStack[items.length];
        for (int i = 0; i < items.length; i++) {
            if (!items[i].isEmpty()) {
                try {
                    byte[] bytes = Base64.getDecoder().decode(items[i]);
                    content[i] = ItemStack.deserializeBytes(bytes);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        inv.setContents(content);
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, String @NotNull [] args) {
        if (command.getName().equalsIgnoreCase("enderchest") && sender instanceof Player player) {
            if (!player.hasPermission("enderchest.admin")) {
                player.sendMessage(Component.text("Keine Berechtigung", NamedTextColor.RED));
                return true;
            }

            if (args.length != 1) {
                player.sendMessage(Component.text("Benutzung: /enderchest <Spieler>", NamedTextColor.RED));
                return true;
            }

            OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[0]);
            if (target == null) target = Bukkit.getOfflinePlayer(args[0]);

            if (target.hasPlayedBefore() || target.isOnline()) {
                OfflinePlayer finalTarget = target;
                loadEnderchest(finalTarget.getUniqueId(), true, realInv -> Bukkit.getScheduler().runTask(this, () -> {
                    Inventory adminView = Bukkit.createInventory(null, realInv.getSize(), Component.text("Endertruhe von " + finalTarget.getName()).color(NamedTextColor.DARK_PURPLE));
                    adminView.setContents(realInv.getContents());

                    player.openInventory(adminView);

                    EnderchestListener.viewingAdmins.add(player.getUniqueId());
                    EnderchestListener.activeAdminViews.put(player.getUniqueId(), new EnderchestListener.AdminView(finalTarget.getUniqueId(), adminView));
                }));
            } else {
                player.sendMessage(Component.text("Spieler nicht gefunden!", NamedTextColor.RED));
            }
            return true;
        }

        return false;
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String @NotNull [] args) {
        if (command.getName().equalsIgnoreCase("enderchest") && args.length == 1) {
            return Arrays.stream(Bukkit.getOfflinePlayers())
                    .map(OfflinePlayer::getName)
                    .filter(Objects::nonNull)
                    .filter(name -> name.toLowerCase().startsWith(args[0].toLowerCase()))
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }

    public interface EnderchestCallback<T> {
        void call(T param);
    }
}