package edu.campus.lostfound;

import java.sql.DriverManager;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class FlywayV6MigrationTest {
    @Test
    void upgradesExistingReportsAndPrivateClaimsWithoutClosingOrRemovingThem() throws Exception {
        String url = "jdbc:h2:mem:v6upgrade;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        Flyway.configure().dataSource(url, "sa", "").target("5").load().migrate();
        try (var connection = DriverManager.getConnection(url, "sa", ""); var sql = connection.createStatement()) {
            sql.executeUpdate("INSERT INTO app_users(name,email,password_hash) VALUES ('Student','student@example.test','UNUSED')");
            sql.executeUpdate("INSERT INTO reports(owner_id,kind,title,category,subtype,location,event_date,description,created_at) VALUES (1,'FOUND','Backpack','BAGS','BACKPACK','LIBRARY',CURRENT_DATE,'A black backpack',CURRENT_TIMESTAMP)");
            sql.executeUpdate("INSERT INTO claims(report_id,claimant_id,private_details,created_at) VALUES (1,1,'Private blue mark inside the pocket',CURRENT_TIMESTAMP)");
        }
        Flyway latest = Flyway.configure().dataSource(url, "sa", "").load();
        assertThat(latest.migrate().migrationsExecuted).isEqualTo(1);
        try (var connection = DriverManager.getConnection(url, "sa", ""); var sql = connection.createStatement()) {
            try (var report = sql.executeQuery("SELECT status,review_status,version FROM reports WHERE id=1")) {
                assertThat(report.next()).isTrue();
                assertThat(report.getString("status")).isEqualTo("OPEN");
                assertThat(report.getString("review_status")).isEqualTo("APPROVED");
                assertThat(report.getLong("version")).isZero();
            }
            try (var claim = sql.executeQuery("SELECT status,private_details,version FROM claims WHERE id=1")) {
                assertThat(claim.next()).isTrue();
                assertThat(claim.getString("status")).isEqualTo("PENDING");
                assertThat(claim.getString("private_details")).isEqualTo("Private blue mark inside the pocket");
                assertThat(claim.getLong("version")).isZero();
            }
        }
        assertThat(latest.migrate().migrationsExecuted).isZero();
    }
}
