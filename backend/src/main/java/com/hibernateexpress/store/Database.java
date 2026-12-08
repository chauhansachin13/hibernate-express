package com.hibernateexpress.store;

import java.time.LocalDate;
import java.util.List;

/**
 * Where trips, share links and anonymous alarm results are kept between server restarts.
 *
 * <p>Trip state arrives here already sealed ({@link Sealer}) and keyed by a hash of the trip id or
 * share token, so the database never holds a location, a stop name or a usable link in plain text.
 */
public interface Database extends AutoCloseable {

  /** A saved trip: a hash of its id, when its phone was last heard from, its sealed state. */
  record SavedTrip(String key, long lastSeen, byte[] state) {}

  /** A "how the shared ride ended" note: a hash of the share token, when, the sealed note. */
  record SavedNote(String key, long endedAt, byte[] note) {}

  /**
   * One anonymous measurement of an alarm on a real ride, from a rider who agreed to share it.
   *
   * @param day the date (UTC) only: no time of day
   * @param error true value minus the setting: positive rang early, negative late
   */
  record Result(
      LocalDate day,
      String version,
      String mode,
      String rule,
      double target,
      double error,
      double gpsGapSec,
      double accuracyM) {}

  /** One save: everything written in a single transaction. */
  record Changes(
      List<SavedTrip> trips,
      List<String> deletedTrips,
      List<SavedNote> notes,
      List<String> deletedNotes,
      List<Result> results) {

    public boolean isEmpty() {
      return trips.isEmpty() && deletedTrips.isEmpty() && notes.isEmpty() && deletedNotes.isEmpty() && results.isEmpty();
    }
  }

  /** How the measured alarms of one rule did: error percentiles (positive early, negative late). */
  record RuleSummary(String rule, int count, double p10, double median, double p90, double worstLate) {}

  /** Thrown when the database can't be reached or refuses a statement. */
  final class DatabaseException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public DatabaseException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  List<SavedTrip> loadTrips();

  List<SavedNote> loadNotes();

  void save(Changes changes);

  /** Deletes trips not heard from since {@code tripsSeenBefore} and notes older than {@code notesEndedBefore}. */
  void sweep(long tripsSeenBefore, long notesEndedBefore);

  /** Per rule (distance, time, arrival), how far off the shared alarm results were. */
  List<RuleSummary> accuracy();

  @Override
  void close();
}
