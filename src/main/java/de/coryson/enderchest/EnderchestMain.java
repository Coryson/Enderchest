package de.coryson.enderchest;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.*;

import java.sql.*;
import java.util.*;
import java.util.Base64;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.stream.Collectors;

import static de.coryson.enderchest.CommandErrorHelper.sendCommandError;

public class EnderchestMain extends JavaPlugin implements Listener, TabExecutor {

    private HikariDataSource dataSource;
    private final Map<UUID, Inventory> enderchestCache = new ConcurrentHashMap<>();
    private BukkitTask adminViewSyncTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        enderchestCache.clear();

        if (!connectDatabase()) {
            getLogger().severe("Es konnte keine Verbindung zur Datenbank hergestellt werden. Bitte überprüfen Sie die Konfiguration.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        createTable();

        Bukkit.getPluginManager().registerEvents(new EnderchestListener(this), this);
        Objects.requireNonNull(this.getCommand("enderchest")).setExecutor(this);
        Objects.requireNonNull(this.getCommand("enderchest")).setTabCompleter(this);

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
        if (adminViewSyncTask != null) adminViewSyncTask.cancel();
        if (dataSource != null && !dataSource.isClosed()) dataSource.close();
        enderchestCache.clear();
    }

    private boolean connectDatabase() {
        try {
            FileConfiguration config = getConfig();
            String database = config.getString("database.name", "");
            String username = config.getString("database.username", "");
            String password = config.getString("database.password", "");
            boolean useSocket = config.getBoolean("database.use-socket", true);
            String socketPath = config.getString("database.socket", "/var/run/mysqld/mysqld.sock");
            String host = config.getString("database.host", "localhost");
            int port = config.getInt("database.port", 3306);

            HikariConfig hikariConfig = new HikariConfig();
            if (useSocket) {
                hikariConfig.setJdbcUrl("jdbc:mysql://localhost:3306/" + database + "?useUnixSocket=true&unixSocketPath=" + socketPath);
            } else {
                hikariConfig.setJdbcUrl("jdbc:mysql://" + host + ":" + port + "/" + database);
            }
            hikariConfig.setUsername(username);
            hikariConfig.setPassword(password);
            hikariConfig.setMaximumPoolSize(10);
            hikariConfig.setConnectionTimeout(30000);
            hikariConfig.setIdleTimeout(600000);
            hikariConfig.setMaxLifetime(1800000);
            hikariConfig.setKeepaliveTime(300000);
            hikariConfig.setValidationTimeout(5000);
            hikariConfig.setConnectionTestQuery("SELECT 1");
            hikariConfig.setInitializationFailTimeout(-1);

            dataSource = new HikariDataSource(hikariConfig);
            return true;
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "Fehler beim aufbauen der Datenbankverbindung:", e);
            return false;
        }
    }

    private void createTable() {
        try (Connection conn = dataSource.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("CREATE TABLE IF NOT EXISTS enderchests (uuid VARCHAR(36) PRIMARY KEY, items LONGTEXT)");
        } catch (SQLException e) {
            getLogger().log(Level.SEVERE, "Fehler beim Erstellen der Tabelle:", e);
        }
    }

    public void saveEnderchest(UUID uuid, Inventory inv) {
        CompletableFuture.runAsync(() -> {
            try (Connection conn = dataSource.getConnection(); PreparedStatement stmt = conn.prepareStatement("REPLACE INTO enderchests (uuid, items) VALUES (?, ?)")) {
                stmt.setString(1, uuid.toString());
                stmt.setString(2, encodeInventory(inv));
                stmt.executeUpdate();
            } catch (SQLException e) {
                getLogger().log(Level.SEVERE, "Fehler beim speichern:", e);
            }
        });
    }

    public void loadEnderchest(UUID uuid, boolean adminView, EnderchestCallback<Inventory> callback) {
        CompletableFuture.runAsync(() -> {
            try (Connection conn = dataSource.getConnection(); PreparedStatement stmt = conn.prepareStatement("SELECT items FROM enderchests WHERE uuid = ?")) {
                stmt.setString(1, uuid.toString());
                ResultSet rs = stmt.executeQuery();

                Inventory inv = enderchestCache.computeIfAbsent(uuid, id -> Bukkit.createInventory(null, 54, Component.text("Endertruhe").color(NamedTextColor.DARK_PURPLE)));
                if (rs.next()) decodeInventory(rs.getString("items"), inv);
                callback.call(inv);
            } catch (SQLException e) {
                getLogger().log(Level.SEVERE, "Fehler beim laden:", e);
            }
        });
    }

    private String encodeInventory(Inventory inv) {
        List<String> items = new ArrayList<>();
        for (ItemStack item : inv.getContents()) {
            if (item != null) items.add(Base64.getEncoder().encodeToString(item.serializeAsBytes()));
            else items.add("");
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
                sendCommandError(player, "/enderchest");
                return true;
            }

            OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(args[0]);
            if (target == null) target = Bukkit.getOfflinePlayer(args[0]);

            if (target.hasPlayedBefore() || target.isOnline()) {
                OfflinePlayer finalTarget = target;
                loadEnderchest(finalTarget.getUniqueId(), true, realInv -> Bukkit.getScheduler().runTask(this, () -> {
                    Inventory adminView = Bukkit.createInventory(null, realInv.getSize(),
                            Component.text("Endertruhe von ", NamedTextColor.DARK_PURPLE)
                                    .append(Component.text(Objects.requireNonNull(finalTarget.getName()), NamedTextColor.DARK_PURPLE).decorate(TextDecoration.BOLD)));
                    adminView.setContents(realInv.getContents());

                    player.openInventory(adminView);

                    EnderchestListener.viewingAdmins.add(player.getUniqueId());
                    EnderchestListener.activeAdminViews.put(player.getUniqueId(), new EnderchestListener.AdminView(finalTarget.getUniqueId(), adminView));
                }));
            } else {
                player.sendMessage(Component.text("Spieler nicht gefunden", NamedTextColor.RED));
            }
            return true;
        }
        return false;
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String @NotNull [] args) {
        if (command.getName().equalsIgnoreCase("enderchest") && sender instanceof Player player && player.hasPermission("enderchest.admin") && args.length == 1) {
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(name -> name.toLowerCase().startsWith(args[0].toLowerCase()))
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }

    public interface EnderchestCallback<T> {
        void call(T param);
    }
}
