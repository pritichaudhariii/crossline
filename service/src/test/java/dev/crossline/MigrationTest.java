package dev.crossline;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

class MigrationTest {

    @Test
    void version2KeepsAlertsThatWereStillWaitingToBePublished() {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine")) {
            postgres.start();
            var database = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            Flyway.configure().dataSource(database).target("1").load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(database);
            jdbc.update("""
                    insert into outbox (event_id, channels, published_at, payload) values
                    ('1-1', '{}', now(), '{}'),
                    ('2-1', '{email}', null, '{"eventId":"2-1","userId":7,"alertId":2,"symbol":"AAPL","direction":"ABOVE",
                      "threshold":187.0000,"price":187.3050,"tradedAt":"2026-12-15T15:30:05.123456+00:00","email":"a@example.com"}')""");

            Flyway.configure().dataSource(database).load().migrate();

            assertThat(jdbc.queryForList("select * from outbox")).singleElement().satisfies(row -> assertThat(row)
                    .containsEntry("event_id", "2-1").containsEntry("user_id", 7L).containsEntry("threshold", 1_870_000L)
                    .containsEntry("price", 1_873_050L).containsEntry("email", "a@example.com").containsEntry("phone", null));
        }
    }
}
