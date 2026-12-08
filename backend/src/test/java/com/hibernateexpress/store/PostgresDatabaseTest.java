package com.hibernateexpress.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hibernateexpress.store.Database.Changes;
import com.hibernateexpress.store.Database.Result;
import com.hibernateexpress.store.Database.RuleSummary;
import com.hibernateexpress.store.Database.SavedNote;
import com.hibernateexpress.store.Database.SavedTrip;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Runs against a real PostgreSQL when HX_TEST_DATABASE_URL points at a scratch database (its
 * tables are dropped first), for example jdbc:postgresql://localhost:5432/hx_test?user=postgres.
 */
@EnabledIfEnvironmentVariable(named = "HX_TEST_DATABASE_URL", matches = "jdbc:postgresql:.+")
public class PostgresDatabaseTest {

  static final String URL = System.getenv("HX_TEST_DATABASE_URL");
  static final long T0 = 1_800_000_000_000L;

  /** Drops every table, so each test also creates the schema from nothing. */
  public static void reset() throws SQLException {
    try (Connection c = DriverManager.getConnection(URL);
        Statement st = c.createStatement()) {
      st.execute("DROP TABLE IF EXISTS trips, ended_shares, alarm_results, schema_version");
    }
  }

  static Changes trips(SavedTrip... trips) {
    return new Changes(List.of(trips), List.of(), List.of(), List.of(), List.of());
  }

  static Result result(String rule, double error) {
    return new Result(LocalDate.of(2026, 12, 8), "2.1.0", "road", rule, rule.equals("time") ? 300 : 2000, error, 1, 8);
  }

  @BeforeEach
  void clean() throws SQLException {
    reset();
  }

  @Test
  void createsTheSchemaOnceThenKeepsAndUpdatesTrips() throws SQLException {
    try (PostgresDatabase a = new PostgresDatabase(URL, null, null);
        PostgresDatabase b = new PostgresDatabase(URL, null, null)) {
      assertTrue(a.loadTrips().isEmpty());
      assertTrue(b.loadTrips().isEmpty(), "a second server finds the schema already there");
      a.save(trips(new SavedTrip("k1", T0, new byte[] {1, 2, 3}), new SavedTrip("k2", T0 + 5, new byte[] {4})));
      a.save(trips(new SavedTrip("k1", T0 + 9, new byte[] {9, 9})));
      Map<String, SavedTrip> rows = b.loadTrips().stream().collect(Collectors.toMap(SavedTrip::key, Function.identity()));
      assertEquals(2, rows.size());
      assertArrayEquals(new byte[] {9, 9}, rows.get("k1").state());
      assertEquals(T0 + 9, rows.get("k1").lastSeen(), "times come back to the millisecond");
      a.save(new Changes(List.of(), List.of("k2"), List.of(), List.of(), List.of()));
      assertEquals(List.of("k1"), b.loadTrips().stream().map(SavedTrip::key).toList());
    }
    try (Connection c = DriverManager.getConnection(URL);
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery("SELECT count(*), max(version) FROM schema_version")) {
      rs.next();
      assertEquals(1, rs.getInt(1), "migrated once");
      assertEquals(1, rs.getInt(2));
    }
  }

  @Test
  void notesAndTheSweepForgetOldRows() {
    try (PostgresDatabase db = new PostgresDatabase(URL, null, null)) {
      db.save(new Changes(
          List.of(new SavedTrip("old", T0, new byte[] {1}), new SavedTrip("new", T0 + 3_600_000, new byte[] {2})),
          List.of(),
          List.of(new SavedNote("n-old", T0, new byte[] {3}), new SavedNote("n-new", T0 + 3_600_000, new byte[] {4})),
          List.of(),
          List.of()));
      db.sweep(T0 + 1, T0 + 1);
      assertEquals(List.of("new"), db.loadTrips().stream().map(SavedTrip::key).toList());
      assertEquals(List.of("n-new"), db.loadNotes().stream().map(SavedNote::key).toList());
      db.save(new Changes(List.of(), List.of(), List.of(), List.of("n-new"), List.of()));
      assertTrue(db.loadNotes().isEmpty());
    }
  }

  @Test
  void summarisesResultsWithTheSamePercentilesAsTheMemoryVersion() {
    double[] distance = {-12, -4, -1, 0, 3, 8, 15, 40};
    double[] time = {-20, 10, 30};
    List<Result> results = new ArrayList<>();
    for (double e : distance) results.add(result("distance", e));
    for (double e : time) results.add(result("time", e));
    MemoryDatabase memory = new MemoryDatabase();
    memory.save(new Changes(List.of(), List.of(), List.of(), List.of(), results));
    try (PostgresDatabase db = new PostgresDatabase(URL, null, null)) {
      db.save(new Changes(List.of(), List.of(), List.of(), List.of(), results));
      List<RuleSummary> pg = db.accuracy();
      List<RuleSummary> mem = memory.accuracy();
      assertEquals(2, pg.size());
      for (int i = 0; i < 2; i++) {
        assertEquals(mem.get(i).rule(), pg.get(i).rule());
        assertEquals(mem.get(i).count(), pg.get(i).count());
        assertEquals(mem.get(i).p10(), pg.get(i).p10(), 1e-9);
        assertEquals(mem.get(i).median(), pg.get(i).median(), 1e-9);
        assertEquals(mem.get(i).p90(), pg.get(i).p90(), 1e-9);
        assertEquals(mem.get(i).worstLate(), pg.get(i).worstLate(), 1e-9);
      }
      assertEquals(1.5, pg.get(0).median(), 1e-9);
      assertEquals(-12, pg.get(0).worstLate(), 1e-9);
    }
  }

  @Test
  void aFailedSaveChangesNothing() {
    try (PostgresDatabase db = new PostgresDatabase(URL, null, null)) {
      Result bad = new Result(LocalDate.of(2026, 12, 8), "2.1.0", "road", "bogus", 1, 1, 1, 1);
      Changes changes = new Changes(List.of(new SavedTrip("k", T0, new byte[] {1})), List.of(), List.of(), List.of(), List.of(bad));
      assertThrows(Database.DatabaseException.class, () -> db.save(changes));
      assertTrue(db.loadTrips().isEmpty(), "the trip was rolled back with the bad result");
    }
  }

  @Test
  void reconnectsAfterTheConnectionIsCut() throws SQLException {
    try (PostgresDatabase db = new PostgresDatabase(URL, null, null)) {
      db.save(trips(new SavedTrip("k", T0, new byte[] {1})));
      try (Connection admin = DriverManager.getConnection(URL);
          Statement st = admin.createStatement()) {
        st.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity "
            + "WHERE application_name = 'hibernate-express' AND pid <> pg_backend_pid()");
      }
      try {
        db.save(trips(new SavedTrip("k", T0 + 1, new byte[] {2})));
      } catch (Database.DatabaseException expected) {
        // The first call may find the connection dead; it is dropped and opened again next time.
      }
      db.save(trips(new SavedTrip("k", T0 + 2, new byte[] {3})));
      assertArrayEquals(new byte[] {3}, db.loadTrips().get(0).state());
    }
  }

  @Test
  void onlyTakesPostgresUrls() {
    assertThrows(IllegalArgumentException.class, () -> new PostgresDatabase("jdbc:mysql://localhost/x", "u", "p"));
  }
}
