package net.mysterria.reporter.domain.profile.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReferralsSectionTest {

    @Test
    void listsFriendsOfEachPlayerWithoutVoidedOnes(@TempDir Path folder) throws Exception {
        UUID referrer = UUID.randomUUID();
        UUID friend = UUID.randomUUID();
        Path file = folder.resolve("referrals.db");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE referral (invited TEXT, referrer TEXT, status TEXT, same_ip INTEGER, active_days INTEGER, created_at INTEGER)");
            statement.execute("CREATE TABLE milestone (invited TEXT, milestone TEXT, reached_at INTEGER)");
            statement.execute("INSERT INTO referral VALUES ('" + friend + "', '" + referrer + "', 'HELD', 1, 3, 1)");
            statement.execute("INSERT INTO referral VALUES ('" + UUID.randomUUID() + "', '" + referrer + "', 'VOID', 0, 9, 2)");
            statement.execute("INSERT INTO milestone VALUES ('" + friend + "', 'sequence-8', 2), ('" + friend + "', 'prologue', 1)");
        }

        Map<String, Object> expected = Map.of("uuid", friend.toString(), "activeDays", 3, "reached", List.of("prologue", "sequence-8"));
        assertEquals(Map.of(referrer, Map.of("friends", List.of(expected))), ProfileScanService.referrals(file));
    }
}
