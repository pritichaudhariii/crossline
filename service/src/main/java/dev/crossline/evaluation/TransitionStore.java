package dev.crossline.evaluation;

import dev.crossline.engine.Transition;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

/**
 * Saves a batch of transitions in one transaction: the alerts' new state, and an outbox row for each
 * firing. Running the same batch again changes nothing, so a write whose outcome is unknown can simply
 * be repeated.
 */
public class TransitionStore {

    private static final String UPDATE_ALERTS = """
            update alert a
               set armed = t.armed,
                   firings = greatest(a.firings, t.firings),
                   last_fired_at = coalesce(timestamptz 'epoch' + t.fired_micros * interval '1 microsecond', a.last_fired_at)
              from unnest(?::bigint[], ?::boolean[], ?::int[], ?::bigint[]) as t(id, armed, firings, fired_micros)
             where a.id = t.id
            """;

    // Joining alert drops firings of alerts deleted in the meantime. Contact details go in only for the
    // channels the user picked.
    private static final String INSERT_OUTBOX = """
            insert into outbox (event_id, user_id, alert_id, symbol, direction, threshold, price, traded_at, email, phone)
            select t.event_id, a.user_id, a.id, a.symbol, a.direction, a.threshold, t.price,
                   timestamptz 'epoch' + t.traded_micros * interval '1 microsecond',
                   case when a.notify_email then u.email end,
                   case when a.notify_sms then u.phone end
              from unnest(?::text[], ?::bigint[], ?::bigint[], ?::bigint[]) as t(event_id, alert_id, price, traded_micros)
              join alert a on a.id = t.alert_id
              join app_user u on u.id = a.user_id
            on conflict (event_id) do nothing
            """;

    private final DataSource database;

    public TransitionStore(DataSource database) {
        this.database = database;
    }

    private record State(boolean armed, int firings, Long firedMicros) {}

    public void save(List<Transition> batch) throws SQLException {
        // An alert can fire and arm again within a batch: the last state wins, the last firing time is kept.
        Map<Long, State> states = new LinkedHashMap<>();
        for (Transition t : batch) {
            State before = states.get(t.alertId());
            states.put(t.alertId(), switch (t.kind()) {
                case FIRED -> new State(false, t.firing(), micros(t));
                case REARMED -> new State(true, t.firing(), before == null ? null : before.firedMicros());
            });
        }
        List<Transition> fired = batch.stream().filter(t -> t.kind() == Transition.Kind.FIRED).toList();

        try (Connection c = database.getConnection()) {
            c.setAutoCommit(false);
            try {
                run(c, UPDATE_ALERTS,
                        c.createArrayOf("bigint", states.keySet().toArray()),
                        c.createArrayOf("boolean", states.values().stream().map(State::armed).toArray()),
                        c.createArrayOf("int", states.values().stream().map(State::firings).toArray()),
                        c.createArrayOf("bigint", states.values().stream().map(State::firedMicros).toArray()));
                if (!fired.isEmpty()) {
                    run(c, INSERT_OUTBOX,
                            c.createArrayOf("text", fired.stream().map(Transition::eventId).toArray()),
                            c.createArrayOf("bigint", fired.stream().map(Transition::alertId).toArray()),
                            c.createArrayOf("bigint", fired.stream().map(Transition::price).toArray()),
                            c.createArrayOf("bigint", fired.stream().map(TransitionStore::micros).toArray()));
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    private static void run(Connection c, String sql, Array... arguments) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql)) {
            for (int i = 0; i < arguments.length; i++) statement.setArray(i + 1, arguments[i]);
            statement.executeUpdate();
        }
    }

    private static Long micros(Transition t) {
        return TimeUnit.NANOSECONDS.toMicros(t.trade().tradedAtEpochNanos());
    }
}
