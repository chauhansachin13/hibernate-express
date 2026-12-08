package com.hibernateexpress.store;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** An in-memory {@link Database} for tests, with a switch to make it unreachable. */
public final class MemoryDatabase implements Database {

  public final Map<String, SavedTrip> trips = new ConcurrentHashMap<>();
  public final Map<String, SavedNote> notes = new ConcurrentHashMap<>();
  public final List<Result> results = new CopyOnWriteArrayList<>();
  public volatile boolean down;
  public volatile int saves;

  private void check() {
    if (down) throw new DatabaseException("Database is down (test)", null);
  }

  @Override
  public List<SavedTrip> loadTrips() {
    check();
    return List.copyOf(trips.values());
  }

  @Override
  public List<SavedNote> loadNotes() {
    check();
    return List.copyOf(notes.values());
  }

  @Override
  public synchronized void save(Changes changes) {
    check();
    changes.trips().forEach(t -> trips.put(t.key(), t));
    changes.deletedTrips().forEach(trips::remove);
    changes.notes().forEach(n -> notes.put(n.key(), n));
    changes.deletedNotes().forEach(notes::remove);
    results.addAll(changes.results());
    saves++;
  }

  @Override
  public void sweep(long tripsSeenBefore, long notesEndedBefore) {
    check();
    trips.values().removeIf(t -> t.lastSeen() < tripsSeenBefore);
    notes.values().removeIf(n -> n.endedAt() < notesEndedBefore);
  }

  @Override
  public List<RuleSummary> accuracy() {
    check();
    Map<String, List<Double>> byRule = new TreeMap<>();
    for (Result r : results) byRule.computeIfAbsent(r.rule(), k -> new ArrayList<>()).add(r.error());
    List<RuleSummary> out = new ArrayList<>();
    byRule.forEach((rule, errors) -> {
      errors.sort(Comparator.naturalOrder());
      out.add(new RuleSummary(rule, errors.size(), percentile(errors, 0.1), percentile(errors, 0.5), percentile(errors, 0.9), errors.get(0)));
    });
    return out;
  }

  /** The same continuous percentile as PostgreSQL's percentile_cont. */
  public static double percentile(List<Double> sorted, double q) {
    double pos = q * (sorted.size() - 1);
    int lo = (int) Math.floor(pos);
    int hi = Math.min(sorted.size() - 1, lo + 1);
    return sorted.get(lo) + (sorted.get(hi) - sorted.get(lo)) * (pos - lo);
  }

  @Override
  public void close() {}
}
