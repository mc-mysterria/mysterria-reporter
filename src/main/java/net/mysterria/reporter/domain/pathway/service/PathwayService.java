package net.mysterria.reporter.domain.pathway.service;

import dev.ua.ikeepcalm.coi.api.CircleOfImaginationApi;
import dev.ua.ikeepcalm.coi.api.model.PathwayView;
import lombok.Data;
import net.mysterria.reporter.MysterriaReporter;
import net.mysterria.reporter.config.ReporterConfig;
import net.mysterria.reporter.domain.pathway.model.BeyonderRoster;
import net.mysterria.reporter.domain.pathway.model.PlayerPathway;
import net.mysterria.reporter.util.file.FileStamp;
import net.mysterria.reporter.util.file.StableFiles;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.scheduler.BukkitTask;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

public class PathwayService {

    private static final Path BEYONDERS = Path.of("plugins", "CircleOfImagination", "data", "beyonders");

    private final MysterriaReporter plugin;
    private final CircleOfImaginationApi coi;
    private final ReporterConfig config;
    private final Map<String, CachedPathway> playerCache = new ConcurrentHashMap<>();
    private final Map<UUID, OfflinePathway> offlinePathways = new ConcurrentHashMap<>();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    private final BukkitTask refreshTask;
    private volatile BeyonderRoster roster;

    public PathwayService(MysterriaReporter plugin, CircleOfImaginationApi coi, ReporterConfig config) {
        this.plugin = plugin;
        this.coi = coi;
        this.config = config;
        long intervalTicks = config.getRefreshIntervalMinutes() * 60L * 20L;
        this.refreshTask = intervalTicks > 0
                ? Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::refreshRoster, 1L, intervalTicks)
                : Bukkit.getScheduler().runTaskAsynchronously(plugin, this::refreshRoster);
    }

    public PlayerPathway getPlayerPathway(String playerName) {
        String key = playerName.toLowerCase(Locale.ROOT);
        CachedPathway cached = playerCache.get(key);
        if (cached != null && cached.expiresAt > System.currentTimeMillis()) {
            debug("Cache hit for " + playerName);
            return cached.pathway;
        }
        PlayerPathway pathway = loadPathway(playerName);
        cache(pathway);
        return pathway;
    }

    public BeyonderRoster getRoster() {
        BeyonderRoster current = roster;
        return current != null ? current : refreshRoster();
    }

    public BeyonderRoster refreshRoster() {
        if (!refreshing.compareAndSet(false, true)) {
            return roster;
        }
        try {
            List<PlayerPathway> beyonders = Arrays.stream(Bukkit.getOfflinePlayers())
                    .filter(player -> player.getName() != null)
                    .map(this::loadPathway)
                    .filter(PlayerPathway::isBeyonder)
                    .toList();
            beyonders.forEach(this::cache);
            roster = new BeyonderRoster(beyonders.size(), beyonders, Instant.now().toString());
            if (config.isDebugRefresh()) {
                plugin.getLogger().info("Pathway roster refreshed, " + beyonders.size() + " beyonders");
            }
            return roster;
        } finally {
            refreshing.set(false);
        }
    }

    /** CoI answers only on the main thread: a caller on another thread waits a tick, so it must hold no lock the main thread takes. */
    public Optional<PathwayView> primaryPathway(UUID playerId) {
        if (Bukkit.isPrimaryThread()) {
            return readPrimary(playerId);
        }
        try {
            return Bukkit.getScheduler().callSyncMethod(plugin, () -> readPrimary(playerId)).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while reading Beyonder " + playerId, e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Could not read Beyonder " + playerId, e.getCause());
        }
    }

    public void invalidate(String playerName) {
        playerCache.remove(playerName.toLowerCase(Locale.ROOT));
        offlinePathways.values().removeIf(known -> known.pathway.getPlayerName().equalsIgnoreCase(playerName));
    }

    public void invalidateAll() {
        playerCache.clear();
        offlinePathways.clear();
        roster = null;
    }

    public int cachedPlayers() {
        return playerCache.size();
    }

    public int rosterSize() {
        BeyonderRoster current = roster;
        return current != null ? current.getAmount() : 0;
    }

    public void shutdown() {
        refreshTask.cancel();
        invalidateAll();
    }

    private PlayerPathway loadPathway(String playerName) {
        OfflinePlayer player = Bukkit.getOfflinePlayerIfCached(playerName);
        return player == null ? PlayerPathway.notBeyonder(playerName) : loadPathway(player);
    }

    /** CoI reads an offline player's file on the main thread, so it is asked again only once that file has changed. */
    private PlayerPathway loadPathway(OfflinePlayer player) {
        if (player.isOnline()) {
            return askCoi(player);
        }
        UUID playerId = player.getUniqueId();
        FileStamp stamp = StableFiles.stamp(BEYONDERS.resolve(playerId + ".yml")).orElse(null);
        if (stamp == null) {
            return PlayerPathway.notBeyonder(player.getName());
        }
        OfflinePathway known = offlinePathways.get(playerId);
        if (known == null || !known.stamp.equals(stamp)) {
            known = new OfflinePathway(stamp, askCoi(player));
            offlinePathways.put(playerId, known);
        }
        return known.pathway;
    }

    private PlayerPathway askCoi(OfflinePlayer player) {
        String playerName = player.getName();
        return primaryPathway(player.getUniqueId())
                .map(primary -> new PlayerPathway(playerName, true, primary.getKey(), primary.getSequence(), actingFraction(primary)))
                .orElse(PlayerPathway.notBeyonder(playerName));
    }

    private Optional<PathwayView> readPrimary(UUID playerId) {
        return coi.beyonders().find(playerId)
                .flatMap(view -> view.getOwnedPathways().stream().min(Comparator.comparingInt(PathwayView::getSequence)));
    }

    private static double actingFraction(PathwayView pathway) {
        return pathway.getRequired() > 0 ? (double) pathway.getActing() / pathway.getRequired() : 0.0;
    }

    private void cache(PlayerPathway pathway) {
        if (playerCache.size() >= config.getMaxPlayerEntries()) {
            long now = System.currentTimeMillis();
            playerCache.values().removeIf(entry -> entry.expiresAt <= now);
            if (playerCache.size() >= config.getMaxPlayerEntries()) {
                playerCache.clear();
            }
        }
        long ttlMillis = config.getPlayerTtlMinutes() * 60_000L;
        if (ttlMillis > 0) {
            playerCache.put(pathway.getPlayerName().toLowerCase(Locale.ROOT), new CachedPathway(pathway, System.currentTimeMillis() + ttlMillis));
        }
    }

    private void debug(String message) {
        if (config.isDebugCache()) {
            plugin.getLogger().info(message);
        }
    }

    @Data
    private static class OfflinePathway {
        private final FileStamp stamp;
        private final PlayerPathway pathway;
    }

    @Data
    private static class CachedPathway {
        private final PlayerPathway pathway;
        private final long expiresAt;
    }
}
