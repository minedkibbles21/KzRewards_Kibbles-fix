package com.kzrewards.storage;

import com.kzrewards.model.PlayerData;
import com.kzrewards.model.RewardsData;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;

public final class RewardsStorage {

    private final JavaPlugin plugin;
    private final File legacyYamlFile;
    private final ReentrantLock ioLock = new ReentrantLock();

    private RewardsStorageBackend backend;
    private StorageType storageType;

    public RewardsStorage(JavaPlugin plugin) {
        this.plugin = plugin;
        this.legacyYamlFile = new File(plugin.getDataFolder(), "streak-data.yml");
    }

    public LoadResult load() {
        ioLock.lock();
        try {
            return loadInternal();
        } finally {
            ioLock.unlock();
        }
    }

    private LoadResult loadInternal() {
        String configuredType = plugin.getConfig().getString(
                "database.active-db",
                plugin.getConfig().getString(
                        "active-db",
                        plugin.getConfig().getString("database.type", "sqlite")
                )
        );
        storageType = StorageType.fromString(configuredType);
        if (storageType == null) {
            plugin.getLogger().warning(
                    "Unknown database type '" + configuredType + "'. Falling back to sqlite."
            );
            storageType = StorageType.SQLITE;
        }

        backend = createBackend(storageType);

        RewardsData loaded;
        try {
            backend.init();
            loaded = backend.load();
        } catch (Exception exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Could not load KzRewards data from " + storageType + ".",
                    exception
            );
            closeBackend();
            return LoadResult.failure();
        }

        if (storageType != StorageType.YAML
                && loaded.getPlayers().isEmpty()
                && loaded.getTrackingStartDate() == null
                && legacyYamlFile.exists()) {
            try {
                YamlRewardsStorage yaml = new YamlRewardsStorage(plugin, legacyYamlFile);
                RewardsData legacyData = yaml.load();
                for (PlayerData player : legacyData.getPlayers().values()) {
                    player.markDirty();
                }
                backend.save(legacyData);
                loaded = legacyData;
                plugin.getLogger().info(
                        "Migrated " + loaded.getPlayers().size()
                                + " player(s) from streak-data.yml to " + storageType + "."
                );
            } catch (Exception exception) {
                plugin.getLogger().log(
                        Level.SEVERE,
                        "Failed to migrate streak-data.yml into " + storageType + ".",
                        exception
                );
                closeBackend();
                return LoadResult.failure();
            }
        }

        plugin.getLogger().info(
                "Loaded data for " + loaded.getPlayers().size() + " player(s) from " + storageType + "."
        );
        return LoadResult.success(loaded);
    }

    private RewardsStorageBackend createBackend(StorageType type) {
        if (type == StorageType.YAML) {
            return new YamlRewardsStorage(plugin, legacyYamlFile);
        }
        if (type == StorageType.MONGODB) {
            return new MongoRewardsStorage(plugin);
        }
        return new SqlRewardsStorage(plugin, type);
    }

    public boolean save(RewardsData rewardsData) {
        ioLock.lock();
        try {
            if (backend == null) {
                return false;
            }
            backend.save(rewardsData);
            return true;
        } catch (Exception exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Could not save KzRewards data to " + storageType + ".",
                    exception
            );
            return false;
        } finally {
            ioLock.unlock();
        }
    }

    public void close() {
        ioLock.lock();
        try {
            closeBackend();
        } finally {
            ioLock.unlock();
        }
    }

    private void closeBackend() {
        if (backend != null) {
            try {
                backend.close();
            } catch (RuntimeException exception) {
                plugin.getLogger().log(Level.WARNING, "Error while closing storage backend.", exception);
            }
            backend = null;
        }
    }

    public StorageType getStorageType() {
        return storageType;
    }

    public static final class LoadResult {

        private final boolean successful;
        private final RewardsData rewardsData;

        private LoadResult(boolean successful, RewardsData rewardsData) {
            this.successful = successful;
            this.rewardsData = rewardsData;
        }

        public static LoadResult success(RewardsData rewardsData) {
            return new LoadResult(true, rewardsData);
        }

        public static LoadResult failure() {
            return new LoadResult(false, null);
        }

        public boolean isSuccessful() {
            return successful;
        }

        public RewardsData getRewardsData() {
            return rewardsData;
        }
    }
}
