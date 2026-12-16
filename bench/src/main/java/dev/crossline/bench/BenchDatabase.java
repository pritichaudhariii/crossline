package dev.crossline.bench;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.postgresql.PGConnection;

/** A fresh copy of the service's schema holding the generated alerts. */
final class BenchDatabase {
    private BenchDatabase() {}

    static HikariDataSource open(String url, String user, String password) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(10); // as in the service
        return new HikariDataSource(config);
    }

    /** Drops everything in the database and loads the alerts with ids 1 to n. */
    static void reset(HikariDataSource database, List<AlertPopulation.Spec> alerts) throws Exception {
        Flyway flyway = Flyway.configure().dataSource(database).cleanDisabled(false).load();
        flyway.clean();
        flyway.migrate();
        try (Connection c = database.getConnection(); Statement s = c.createStatement()) {
            s.execute("insert into app_user (email, password_hash) values ('bench@example.com', '-')");
            StringBuilder rows = new StringBuilder();
            for (AlertPopulation.Spec a : alerts) {
                rows.append("1\t").append(a.symbol()).append('\t').append(a.direction()).append('\t')
                        .append(a.threshold()).append('\t').append(a.band()).append('\n');
            }
            c.unwrap(PGConnection.class).getCopyAPI().copyIn(
                    "copy alert (user_id, symbol, direction, threshold, band) from stdin", new StringReader(rows.toString()));
            s.execute("vacuum analyze alert");
        }
    }
}
