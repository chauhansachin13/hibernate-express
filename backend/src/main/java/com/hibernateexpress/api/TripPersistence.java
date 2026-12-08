package com.hibernateexpress.api;

import com.hibernateexpress.json.Json;
import com.hibernateexpress.store.Database;
import com.hibernateexpress.store.Sealer;
import com.hibernateexpress.trip.AlarmResult;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Keeps trips, share links and "how it ended" notes in the database, so a restart (a deploy, a
 * crash, the host moving the app) doesn't lose rides in progress. It also stores the anonymous
 * alarm results of riders who chose to share them.
 *
 * <p>A trip's state is sealed ({@link Sealer}) before it leaves the server, and rows are found by
 * a hash of the trip id, never the id itself. Saving runs behind the requests: every few seconds
 * the trips that changed are written in one transaction, so a slow or unreachable database never
 * holds up an alarm. Trips simply live on in memory until it is back.
 */
final class TripPersistence {

  private static final Logger LOG = Logger.getLogger(TripPersistence.class.getName());
  /** Results waiting for the database while it is unreachable; the oldest go first beyond this. */
  private static final int MAX_UNSAVED_RESULTS = 10_000;

  /** What was last written for a trip: its session (to collect late results) and its state. */
  private record Saved(TripSession session, String json) {}

  private final Database db;
  private final Sealer sealer;
  private final TripStore trips;
  private final Services services;
  private final Map<String, Saved> saved = new HashMap<>();
  private final Set<String> savedNotes = new HashSet<>();
  private final List<Database.Result> unsavedResults = new ArrayList<>();
  private boolean failing;

  TripPersistence(Database db, Sealer sealer, TripStore trips, Services services) {
    this.db = db;
    this.sealer = sealer;
    this.trips = trips;
    this.services = services;
  }

  /** Brings back the trips and notes saved before a restart; runs once, before the first request. */
  synchronized void restore() {
    long now = services.wallClock().getAsLong();
    long idleCutoff = now - trips.idleTtlMs();
    int restoredTrips = 0;
    int restoredNotes = 0;
    List<String> badTrips = new ArrayList<>();
    List<String> badNotes = new ArrayList<>();
    try {
      for (Database.SavedTrip row : db.loadTrips()) {
        if (row.lastSeen() < idleCutoff) continue; // too old to matter: the sweep deletes it
        try {
          String json = sealer.open(row.state(), row.key());
          Map<String, Object> state = Json.object(Json.parse(json));
          String id = Json.string(state, "id", "");
          if (id.isEmpty() || !TripStore.key(id).equals(row.key())) throw new IllegalArgumentException("Wrong row");
          TripSession session = TripSession.restore(state, services.router(), services.wallClock());
          trips.restore(id, session);
          saved.put(row.key(), new Saved(session, json));
          restoredTrips++;
        } catch (RuntimeException e) {
          // Sealed with another key, or from a version that can't be read: it can't come back.
          badTrips.add(row.key());
        }
      }
      for (Database.SavedNote row : db.loadNotes()) {
        if (now - row.endedAt() > TripStore.ENDED_TTL_MS) continue;
        try {
          Map<String, Object> note = Json.object(Json.parse(sealer.open(row.note(), row.key())));
          trips.restoreEnded(
              row.key(), new TripStore.Ended(Json.string(note, "stop", "their stop"), Json.bool(note, "arrived", false), row.endedAt()));
          savedNotes.add(row.key());
          restoredNotes++;
        } catch (RuntimeException e) {
          badNotes.add(row.key());
        }
      }
      if (!badTrips.isEmpty() || !badNotes.isEmpty()) {
        db.save(new Database.Changes(List.of(), badTrips, List.of(), badNotes, List.of()));
      }
      // Counts only: no ids, places or positions in the logs.
      LOG.info("Restored " + restoredTrips + " trips and " + restoredNotes + " shared-ride notes from the database"
          + (badTrips.size() + badNotes.size() > 0 ? "; dropped " + (badTrips.size() + badNotes.size()) + " unreadable rows" : ""));
    } catch (RuntimeException e) {
      LOG.log(Level.WARNING, "Could not load saved trips; starting without them", e);
    }
  }

  /** Saves the trips that changed, deletes ended ones, adds new notes and alarm results. */
  synchronized void flush() {
    Map<String, TripSession> live = new HashMap<>();
    List<Database.SavedTrip> upserts = new ArrayList<>();
    Map<String, Saved> written = new HashMap<>();
    trips.forEach((id, session) -> {
      if (session.isDemo()) return;
      String key = TripStore.key(id);
      live.put(key, session);
      String json = Json.stringify(session.save(id));
      Saved before = saved.get(key);
      if (before == null || !before.json().equals(json)) {
        upserts.add(new Database.SavedTrip(key, session.lastSeen(), sealer.seal(json, key)));
        written.put(key, new Saved(session, json));
      }
      collectResults(session);
    });
    List<String> ended = new ArrayList<>();
    saved.forEach((key, entry) -> {
      if (!live.containsKey(key)) {
        ended.add(key);
        collectResults(entry.session()); // results worked out just before the trip ended
      }
    });
    List<Database.SavedNote> notes = new ArrayList<>();
    Set<String> liveNotes = new HashSet<>();
    trips.forEachEnded((key, note) -> {
      liveNotes.add(key);
      if (savedNotes.contains(key)) return;
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("stop", note.stop());
      m.put("arrived", note.arrived());
      notes.add(new Database.SavedNote(key, note.at(), sealer.seal(Json.stringify(m), key)));
    });
    Database.Changes changes = new Database.Changes(upserts, ended, notes, List.of(), List.copyOf(unsavedResults));
    if (changes.isEmpty()) return;
    try {
      db.save(changes);
    } catch (RuntimeException e) {
      if (!failing) LOG.log(Level.WARNING, "Saving trips failed; they stay in memory and saving is retried", e);
      failing = true;
      return;
    }
    if (failing) LOG.info("Saving trips works again");
    failing = false;
    saved.putAll(written);
    ended.forEach(saved::remove);
    notes.forEach(n -> savedNotes.add(n.key()));
    savedNotes.retainAll(liveNotes); // notes gone from memory are deleted from the table by age
    unsavedResults.subList(0, changes.results().size()).clear();
  }

  /** Deletes rows the server no longer needs: idle trips, old notes (a safety net behind flush). */
  synchronized void sweep() {
    long now = services.wallClock().getAsLong();
    try {
      db.sweep(now - trips.idleTtlMs(), now - TripStore.ENDED_TTL_MS);
    } catch (RuntimeException e) {
      LOG.log(Level.INFO, "Database clean-up failed; it runs again later", e);
    }
  }

  List<Database.RuleSummary> accuracy() {
    return db.accuracy();
  }

  void close() {
    db.close();
  }

  private void collectResults(TripSession session) {
    if (!session.sharesResults()) return;
    List<AlarmResult> results = session.engine().takeResults();
    if (results.isEmpty()) return;
    LocalDate day = LocalDate.ofInstant(Instant.ofEpochMilli(services.wallClock().getAsLong()), ZoneOffset.UTC);
    for (AlarmResult r : results) {
      if (unsavedResults.size() >= MAX_UNSAVED_RESULTS) unsavedResults.remove(0);
      unsavedResults.add(
          new Database.Result(day, ApiServer.VERSION, r.mode(), r.rule(), r.target(), r.error(), r.gpsGapSec(), r.accuracyM()));
    }
  }
}
