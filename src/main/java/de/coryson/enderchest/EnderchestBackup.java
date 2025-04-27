package de.coryson.enderchest;

import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;

class EnderchestBackup {

    private final JavaPlugin plugin;
    private final File databaseFile;
    private final File backupFolder;

    public EnderchestBackup(JavaPlugin plugin, File databaseFile) {
        this.plugin = plugin;
        this.databaseFile = databaseFile;
        this.backupFolder = new File(plugin.getDataFolder(), "backups");
        if (!backupFolder.exists()) backupFolder.mkdirs();
    }

    public void createBackup() {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date());
                File backupFile = new File(backupFolder, "enderchests_backup_" + timestamp + ".db");
                Files.copy(databaseFile.toPath(), backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                plugin.getLogger().info("[Enderchest] Backup erfolgreich erstellt: " + backupFile.getName());
            } catch (IOException e) {
                e.printStackTrace();
            }
        });
    }

    public void cleanOldBackups(int days) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            long purgeTime = System.currentTimeMillis() - (days * 24L * 60L * 60L * 1000L);
            File[] files = backupFolder.listFiles();
            if (files == null) return;
            for (File file : files) {
                if (file.lastModified() < purgeTime) {
                    file.delete();
                }
            }
        });
    }

    public static boolean restoreLatestBackup(File targetFile, File dataFolder) {
        File backupFolder = new File(dataFolder, "backups");
        if (!backupFolder.exists()) return false;

        File[] backups = backupFolder.listFiles((dir, name) -> name.endsWith(".db"));
        if (backups == null || backups.length == 0) return false;

        Arrays.sort(backups, Comparator.comparingLong(File::lastModified).reversed());

        try {
            Files.copy(backups[0].toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            e.printStackTrace();
        }

        return false;
    }
}
