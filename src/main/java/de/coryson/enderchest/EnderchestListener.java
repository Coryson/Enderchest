package de.coryson.enderchest;

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.Inventory;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Field;
import java.util.*;
import java.util.logging.Level;

public class EnderchestListener implements Listener {

    private final EnderchestMain plugin;
    private static final Material ENDER_CHEST_MATERIAL = Material.ENDER_CHEST;
    private final Map<Block, Integer> chestUsageCounter = new HashMap<>();
    private final Map<UUID, Block> openedChests = new HashMap<>();
    private final Set<UUID> forcedClosures = new HashSet<>();
    public static final Set<UUID> viewingAdmins = new HashSet<>();
    public static final Map<UUID, AdminView> activeAdminViews = new HashMap<>();

    public EnderchestListener(EnderchestMain plugin) {
        this.plugin = plugin;
    }

    public record AdminView(UUID targetUUID, Inventory adminInventory) {}

    @EventHandler
    public void onInventoryClick(@NotNull InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        String title = PlainTextComponentSerializer.plainText().serialize(event.getView().title());
        if (viewingAdmins.contains(player.getUniqueId())) {
            event.setCancelled(true);
        } else if (title.equals("Endertruhe")) {
            plugin.saveEnderchest(player.getUniqueId(), event.getInventory());
        }
    }

    @EventHandler
    public void onInventoryClose(@NotNull InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        UUID uuid = player.getUniqueId();
        String title = PlainTextComponentSerializer.plainText().serialize(event.getView().title());
        if (viewingAdmins.remove(uuid)) {
            activeAdminViews.remove(uuid);
            return;
        } else if (title.equals("Endertruhe")) {
            plugin.saveEnderchest(player.getUniqueId(), event.getInventory());
        }

        Block block = openedChests.remove(uuid);
        if (block != null) {
            int count = chestUsageCounter.getOrDefault(block, 1) - 1;
            if (count <= 0) {
                chestUsageCounter.remove(block);
                sendChestAnimation(block, false);
                if (!forcedClosures.remove(uuid)) {
                    block.getWorld().playSound(block.getLocation(), Sound.BLOCK_ENDER_CHEST_CLOSE, 1.0f, 1.0f);
                }
            } else {
                chestUsageCounter.put(block, count);
            }
        }
    }

    @EventHandler
    public void onEnderchestInteract(@NotNull PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        if (e.getClickedBlock().getType() != ENDER_CHEST_MATERIAL) return;

        Player player = e.getPlayer();

        if (player.getGameMode() == GameMode.SPECTATOR) {
            plugin.loadEnderchest(player.getUniqueId(), false, inv -> Bukkit.getScheduler().runTask(plugin, () -> player.openInventory(inv)));
            return;
        }

        e.setCancelled(true);

        Block block = e.getClickedBlock();

        if (chestUsageCounter.getOrDefault(block, 0) == 0) {
            sendChestAnimation(block, true);
            block.getWorld().playSound(block.getLocation(), Sound.BLOCK_ENDER_CHEST_OPEN, 1.0f, 1.0f);
        }

        openedChests.put(player.getUniqueId(), block);
        chestUsageCounter.put(block, chestUsageCounter.getOrDefault(block, 0) + 1);

        block.getWorld().spawnParticle(Particle.PORTAL, block.getLocation().add(0.5, 1, 0.5), 30, 0.5, 0.5, 0.5, 0.1);

        plugin.loadEnderchest(player.getUniqueId(), false, inv -> Bukkit.getScheduler().runTask(plugin, () -> player.openInventory(inv)));
    }

    @EventHandler
    public void onBlockBreak(@NotNull BlockBreakEvent e) {
        Block block = e.getBlock();
        if (block.getType() != ENDER_CHEST_MATERIAL) return;

        chestUsageCounter.remove(block);
        List<Player> toKick = new ArrayList<>();

        openedChests.entrySet().removeIf(entry -> {
            if (entry.getValue().equals(block)) {
                Player player = Bukkit.getPlayer(entry.getKey());
                if (player != null && player.isOnline()) toKick.add(player);
                return true;
            }
            return false;
        });

        for (Player player : toKick) {
            forcedClosures.add(player.getUniqueId());
            player.closeInventory();
        }
    }

    @EventHandler
    public void onPlayerJoin(@NotNull PlayerJoinEvent e) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> syncChestStates(e.getPlayer()), 20L);
    }

    @EventHandler
    public void onPlayerTeleport(@NotNull PlayerTeleportEvent e) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> syncChestStates(e.getPlayer()), 20L);
    }

    private void syncChestStates(Player player) {
        for (Block block : chestUsageCounter.keySet()) {
            if (block.getWorld().equals(player.getWorld()) && block.getLocation().distanceSquared(player.getLocation()) <= 4096) {
                sendChestAnimation(block, true);
            }
        }
    }

    private void sendChestAnimation(Block block, boolean open) {
        try {
            Class<?> blockPositionClass = Class.forName("net.minecraft.core.BlockPosition");
            Object blockPosition = blockPositionClass.getConstructor(int.class, int.class, int.class)
                    .newInstance(block.getX(), block.getY(), block.getZ());

            Object enderChestBlock = Class.forName("net.minecraft.world.level.block.Blocks")
                    .getField("ENDER_CHEST").get(null);

            Object packet = Class.forName("net.minecraft.network.protocol.game.PacketPlayOutBlockAction")
                    .getConstructor(blockPositionClass, Class.forName("net.minecraft.world.level.block.Block"), int.class, int.class)
                    .newInstance(blockPosition, enderChestBlock, 1, open ? 1 : 0);

            for (Player player : block.getWorld().getPlayers()) {
                if (player.getLocation().distanceSquared(block.getLocation()) <= 4096) {
                    Object craftPlayer = player.getClass().getMethod("getHandle").invoke(player);
                    Field connectionField = craftPlayer.getClass().getField("connection");
                    Object connection = connectionField.get(craftPlayer);

                    connection.getClass().getMethod("send", Class.forName("net.minecraft.network.protocol.Packet")).invoke(connection, packet);
                }
            }
        } catch (Exception ex) {
            plugin.getLogger().log(Level.SEVERE, "Fehler beim senden der Animation:", ex);
        }
    }
}