package com.hibernateexpress.store;

import java.sql.Array;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * The database on PostgreSQL, through one connection that one thread uses at a time. A dropped
 * connection is opened again on the next call, and the tables are created or upgraded the first
 * time the server connects.
 */
public final class PostgresDatabase implements Database {

  /** Each entry upgrades the schema by one version. Never change one that has shipped: add one. */
  private static final List<List<String>> MIGRATIONS =
      List.of(
          List.of(
              """
              CREATE TABLE trips (
                trip_key  text PRIMARY KEY,
                last_seen timestamptz NOT NULL,
                state     bytea NOT NULL
              )""",
              "CREATE INDEX trips_last_seen ON trips (last_seen)",
              """
              CREATE TABLE ended_shares (
                share_key text PRIMARY KEY,
                ended_at  timestamptz NOT NULL,
                note      bytea NOT NULL
              )""",
              "CREATE INDEX ended_shares_ended_at ON ended_shares (ended_at)",
              """
              CREATE TABLE alarm_results (
                id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                day        date NOT NULL,
                version    text NOT NULL,
                mode       text NOT NULL CHECK (mode IN ('road', 'rail')),
                rule       text NOT NULL CHECK (rule IN ('distance', 'time', 'arrival')),
                target     double precision NOT NULL,
                error      double precision NOT NULL,
                gps_gap_s  double precision NOT NULL,
                accuracy_m double precision NOT NULL
              )"""));

  private interface Work<T> {
    T run(Connection c) throws SQLException;
  }

  private final String url;
  private final Properties props = new Properties();
  private Connection connection;

  /**
   * @param url a JDBC URL such as {@code jdbc:postgresql://host:5432/hibernate?sslmode=verify-full}
   */
  public PostgresDatabase(String url, String user, String password) {
    if (url == null || !url.startsWith("jdbc:postgresql:")) {
      throw new IllegalArgumentException("The database URL must start with jdbc:postgresql:");
    }
    this.url = url;
    if (user != null && !user.isBlank()) props.setProperty("user", user);
    if (password != null && !password.isEmpty()) props.setProperty("password", password);
    props.setProperty("ApplicationName", "hibernate-express");
    props.setProperty("connectTimeout", "10");
    props.setProperty("loginTimeout", "15");
    // A database that stops answering must not hold the saving thread forever.
    props.setProperty("socketTimeout", "30");
    props.setProperty("tcpKeepAlive", "true");
  }

  @Override
  public List<SavedTrip> loadTrips() {
    return run("Loading trips", c -> {
      List<SavedTrip> out = new ArrayList<>();
      try (Statement st = c.createStatement();
          ResultSet rs = st.executeQuery("SELECT trip_key, last_seen, state FROM trips")) {
        while (rs.next()) out.add(new SavedTrip(rs.getString(1), millis(rs.getObject(2, OffsetDateTime.class)), rs.getBytes(3)));
      }
      return out;
    });
  }

  @Override
  public List<SavedNote> loadNotes() {
    return run("Loading shared-ride notes", c -> {
      List<SavedNote> out = new ArrayList<>();
      try (Statement st = c.createStatement();
          ResultSet rs = st.executeQuery("SELECT share_key, ended_at, note FROM ended_shares")) {
        while (rs.next()) out.add(new SavedNote(rs.getString(1), millis(rs.getObject(2, OffsetDateTime.class)), rs.getBytes(3)));
      }
      return out;
    });
  }

  @Override
  public void save(Changes ch) {
    if (ch.isEmpty()) return;
    run("Saving trips", c -> {
      c.setAutoCommit(false);
      try {
        if (!ch.trips().isEmpty()) {
          try (PreparedStatement ps = c.prepareStatement(
              "INSERT INTO trips (trip_key, last_seen, state) VALUES (?, ?, ?) "
                  + "ON CONFLICT (trip_key) DO UPDATE SET last_seen = EXCLUDED.last_seen, state = EXCLUDED.state")) {
            for (SavedTrip t : ch.trips()) {
              ps.setString(1, t.key());
              ps.setObject(2, time(t.lastSeen()));
              ps.setBytes(3, t.state());
              ps.addBatch();
            }
            ps.executeBatch();
          }
        }
        deleteKeys(c, "DELETE FROM trips WHERE trip_key = ANY (?)", ch.deletedTrips());
        if (!ch.notes().isEmpty()) {
          try (PreparedStatement ps = c.prepareStatement(
              "INSERT INTO ended_shares (share_key, ended_at, note) VALUES (?, ?, ?) "
                  + "ON CONFLICT (share_key) DO UPDATE SET ended_at = EXCLUDED.ended_at, note = EXCLUDED.note")) {
            for (SavedNote n : ch.notes()) {
              ps.setString(1, n.key());
              ps.setObject(2, time(n.endedAt()));
              ps.setBytes(3, n.note());
              ps.addBatch();
            }
            ps.executeBatch();
          }
        }
        deleteKeys(c, "DELETE FROM ended_shares WHERE share_key = ANY (?)", ch.deletedNotes());
        if (!ch.results().isEmpty()) {
          try (PreparedStatement ps = c.prepareStatement(
              "INSERT INTO alarm_results (day, version, mode, rule, target, error, gps_gap_s, accuracy_m) "
                  + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            for (Result r : ch.results()) {
              ps.setObject(1, r.day());
              ps.setString(2, r.version());
              ps.setString(3, r.mode());
              ps.setString(4, r.rule());
              ps.setDouble(5, r.target());
              ps.setDouble(6, r.error());
              ps.setDouble(7, r.gpsGapSec());
              ps.setDouble(8, r.accuracyM());
              ps.addBatch();
            }
            ps.executeBatch();
          }
        }
        c.commit();
      } catch (SQLException e) {
        try {
          c.rollback();
        } catch (SQLException ignored) {
          // The connection is gone; run() opens a new one next time.
        }
        throw e;
      } finally {
        try {
          c.setAutoCommit(true);
        } catch (SQLException ignored) {
          // As above.
        }
      }
      return null;
    });
  }

  @Override
  public void sweep(long tripsSeenBefore, long notesEndedBefore) {
    run("Clean-up", c -> {
      try (PreparedStatement trips = c.prepareStatement("DELETE FROM trips WHERE last_seen < ?");
          PreparedStatement notes = c.prepareStatement("DELETE FROM ended_shares WHERE ended_at < ?")) {
        trips.setObject(1, time(tripsSeenBefore));
        trips.executeUpdate();
        notes.setObject(1, time(notesEndedBefore));
        notes.executeUpdate();
      }
      return null;
    });
  }

  @Override
  public List<RuleSummary> accuracy() {
    return run("Reading alarm results", c -> {
      List<RuleSummary> out = new ArrayList<>();
      try (Statement st = c.createStatement();
          ResultSet rs = st.executeQuery(
              """
              SELECT rule, count(*),
                     percentile_cont(0.1) WITHIN GROUP (ORDER BY error),
                     percentile_cont(0.5) WITHIN GROUP (ORDER BY error),
                     percentile_cont(0.9) WITHIN GROUP (ORDER BY error),
                     min(error)
              FROM alarm_results
              GROUP BY rule
              ORDER BY rule""")) {
        while (rs.next()) {
          out.add(new RuleSummary(rs.getString(1), rs.getInt(2), rs.getDouble(3), rs.getDouble(4), rs.getDouble(5), rs.getDouble(6)));
        }
      }
      return out;
    });
  }

  @Override
  public synchronized void close() {
    if (connection != null) {
      try {
        connection.close();
      } catch (SQLException ignored) {
        // Closing anyway.
      }
      connection = null;
    }
  }

  // -------------------------------------------------------------------------- plumbing

  private synchronized <T> T run(String what, Work<T> work) {
    try {
      if (connection == null || connection.isClosed()) {
        Connection c = DriverManager.getConnection(url, props);
        try {
          migrate(c);
        } catch (SQLException e) {
          c.close();
          throw e;
        }
        connection = c;
      }
      return work.run(connection);
    } catch (SQLException e) {
      // Whatever went wrong, the next call starts from a fresh connection.
      close();
      throw new DatabaseException(what + " failed: " + e.getMessage(), e);
    }
  }

  /** Creates the tables, or upgrades them, under a lock so two servers starting together can't race. */
  private static void migrate(Connection c) throws SQLException {
    try (Statement st = c.createStatement()) {
      st.execute("CREATE TABLE IF NOT EXISTS schema_version (version integer NOT NULL)");
      c.setAutoCommit(false);
      try {
        st.execute("LOCK TABLE schema_version IN EXCLUSIVE MODE");
        int current = 0;
        try (ResultSet rs = st.executeQuery("SELECT coalesce(max(version), 0) FROM schema_version")) {
          if (rs.next()) current = rs.getInt(1);
        }
        for (int v = current + 1; v <= MIGRATIONS.size(); v++) {
          for (String sql : MIGRATIONS.get(v - 1)) st.execute(sql);
          st.executeUpdate("INSERT INTO schema_version (version) VALUES (" + v + ")");
        }
        c.commit();
      } catch (SQLException e) {
        c.rollback();
        throw e;
      } finally {
        c.setAutoCommit(true);
      }
    }
  }

  private static void deleteKeys(Connection c, String sql, List<String> keys) throws SQLException {
    if (keys.isEmpty()) return;
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      Array array = c.createArrayOf("text", keys.toArray());
      ps.setArray(1, array);
      ps.executeUpdate();
      array.free();
    }
  }

  private static OffsetDateTime time(long millis) {
    return OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC);
  }

  private static long millis(OffsetDateTime t) {
    return t.toInstant().toEpochMilli();
  }
}
