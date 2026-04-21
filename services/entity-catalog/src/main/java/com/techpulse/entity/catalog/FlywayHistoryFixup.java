package com.techpulse.entity.catalog;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * One-time history repair for the V10 rename that happened in the fix/backend-data-gaps PR rebase:
 * what was once V10__Technology_Urls on a feature branch became V11__Technology_Urls once main
 * merged its own V10__Model_Training_Support. Any environment that applied the old V10 ends up with
 * a history row whose description/checksum no longer matches the binary, causing Flyway start-up to
 * fail with "migration mismatch".
 *
 * <p>Before calling migrate(), this deletes the stale row so Flyway treats V10 as unapplied. The
 * canonical V10 (Model Training Support) and V11 (Technology Urls) both use IF NOT EXISTS and are
 * safe to re-apply.
 */
@Configuration
public class FlywayHistoryFixup {
    private static final Logger log = LoggerFactory.getLogger(FlywayHistoryFixup.class);

    @Bean
    public FlywayMigrationStrategy repairV10Rename(DataSource dataSource) {
        return flyway -> {
            repairHistoryIfNeeded(flyway, dataSource);
            flyway.migrate();
        };
    }

    private void repairHistoryIfNeeded(Flyway flyway, DataSource dataSource) {
        String expectedV10Description = findDescription(flyway, "10");
        if (expectedV10Description == null) {
            return;
        }
        try (Connection c = dataSource.getConnection()) {
            if (!flywayHistoryTableExists(c, flyway)) {
                return;
            }
            String appliedDesc = findAppliedDescription(c, flyway, "10");
            if (appliedDesc == null || appliedDesc.equalsIgnoreCase(expectedV10Description)) {
                return;
            }
            log.warn(
                    "[flyway] V10 history mismatch — applied='{}' expected='{}'. Deleting stale row so the correct V10 migration can re-run (IF NOT EXISTS makes it idempotent).",
                    appliedDesc,
                    expectedV10Description);
            try (PreparedStatement ps =
                    c.prepareStatement(
                            "DELETE FROM "
                                    + quoteIdentifier(flyway.getConfiguration().getTable())
                                    + " WHERE version = ?")) {
                ps.setString(1, "10");
                int deleted = ps.executeUpdate();
                log.warn("[flyway] deleted {} stale V10 row(s)", deleted);
            }
        } catch (Exception ex) {
            log.warn("[flyway] history repair skipped: {}", ex.getMessage());
        }
    }

    private static String findDescription(Flyway flyway, String version) {
        for (MigrationInfo info : flyway.info().all()) {
            if (info.getVersion() != null && version.equals(info.getVersion().toString())) {
                return info.getDescription();
            }
        }
        return null;
    }

    private static boolean flywayHistoryTableExists(Connection c, Flyway flyway)
            throws java.sql.SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT 1 FROM information_schema.tables WHERE table_name = ?")) {
            ps.setString(1, flyway.getConfiguration().getTable());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static String findAppliedDescription(Connection c, Flyway flyway, String version)
            throws java.sql.SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT description FROM "
                                + quoteIdentifier(flyway.getConfiguration().getTable())
                                + " WHERE version = ?")) {
            ps.setString(1, version);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static String quoteIdentifier(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }
}
