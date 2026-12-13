package net.mysterria.reporter.domain.beyonder.service;

import io.javalin.http.HttpStatus;
import lombok.RequiredArgsConstructor;
import net.mysterria.reporter.MysterriaReporter;
import net.mysterria.reporter.domain.beyonder.model.BeyonderFile;
import net.mysterria.reporter.domain.beyonder.model.BeyonderLogs;
import net.mysterria.reporter.domain.beyonder.model.BlessRequest;
import net.mysterria.reporter.domain.beyonder.model.BlessResult;
import net.mysterria.reporter.domain.beyonder.model.RebirthRequest;
import net.mysterria.reporter.util.api.ApiException;
import net.mysterria.reporter.util.file.ServerFiles;
import org.bukkit.OfflinePlayer;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

@RequiredArgsConstructor
public class BeyonderService {

    private static final int MAX_LOG_LINES = 10_000;

    private final MysterriaReporter plugin;

    public BlessResult bless(BlessRequest request) {
        throw new ApiException(HttpStatus.NOT_IMPLEMENTED, "CircleOfImagination 1.6 cannot create a Beyonder for an offline player");
    }

    public RebirthRequest rebirth(RebirthRequest request) {
        throw new ApiException(HttpStatus.NOT_IMPLEMENTED, "CircleOfImagination 1.6 cannot remove a Beyonder of an offline player");
    }

    public BeyonderFile beyonderFile(String player) {
        OfflinePlayer known = plugin.getServer().getOfflinePlayerIfCached(player);
        return Optional.ofNullable(known)
                .flatMap(offline -> ServerFiles.readCoiFile("data/beyonders/" + offline.getUniqueId() + ".yml"))
                .map(data -> new BeyonderFile(player, data))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "No beyonder data file for " + player));
    }

    public CompletableFuture<BeyonderLogs> logs(String player, int amount) {
        if (amount < 1 || amount > MAX_LOG_LINES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "amount must be between 1 and " + MAX_LOG_LINES);
        }
        CompletableFuture<Void> flushed = new CompletableFuture<>();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), "coi admin diag flush player " + player);
            flushed.complete(null);
        });
        return flushed.thenApplyAsync(ignored -> ServerFiles.tailCoiFile("logs/" + player + ".log", amount)
                .map(lines -> new BeyonderLogs(player, amount, lines.size(), lines, !lines.isEmpty()))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "No activity log for " + player)));
    }
}
