package com.hibernateexpress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hibernateexpress.geo.Geo;
import com.hibernateexpress.geo.LatLng;
import com.hibernateexpress.json.Json;
import com.hibernateexpress.route.RouteLine;
import com.hibernateexpress.sim.AccuracySimulation;
import com.hibernateexpress.trip.AlarmReason;
import com.hibernateexpress.trip.AlarmSettings;
import com.hibernateexpress.trip.EngineOptions;
import com.hibernateexpress.trip.Fix;
import com.hibernateexpress.trip.RouteData;
import com.hibernateexpress.trip.RouteProvider;
import com.hibernateexpress.trip.TravelMode;
import com.hibernateexpress.trip.TripEngine;
import com.hibernateexpress.trip.TripPhase;
import com.hibernateexpress.trip.TripSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** A server restart in the middle of a ride must not change when the alarm rings. */
class RestartTest {

  static final LatLng W = AccuracySimulation.WARANGAL;
  static final RouteLine LINE = new RouteLine(AccuracySimulation.walk(W, new double[][] {{90, 20_000}}, 100));
  static final AlarmSettings TWO_KM = AlarmSettings.of(2000, 0);

  /** Straight road routes from anywhere (a restored trip asks again from its last fix). */
  static final RouteProvider ROUTER = (from, to) -> {
    double d = Geo.haversine(from, to);
    List<LatLng> points = new ArrayList<>(AccuracySimulation.walk(from, new double[][] {{Geo.bearing(from, to), d}}, 100));
    points.set(points.size() - 1, to);
    return CompletableFuture.completedFuture(new RouteData(points, d, d / 15, RouteData.Kind.ROAD, "test"));
  };

  record Ring(AlarmReason reason, double left, long t) {}

  /** What the database does to a trip: only what saveState() wrote, through JSON, survives. */
  static TripEngine restart(TripEngine old, long[] clock, AlarmSettings settings, EngineOptions opts) {
    Map<String, Object> saved = Json.object(Json.parse(Json.stringify(old.saveState())));
    old.dispose();
    return TripEngine.restore(saved, LINE.end(), settings, ROUTER, () -> clock[0], opts);
  }

  /**
   * Drives the line at 10 m/s with a noisy fix every second, answering each alarm at once. The
   * server restarts when {@code restartAt} metres have been driven (never if negative).
   */
  static List<Ring> drive(double restartAt) {
    long[] clock = {0};
    Random noise = new Random(42);
    TripEngine engine = new TripEngine(LINE.end(), TWO_KM, ROUTER, () -> clock[0], EngineOptions.defaults(), null);
    List<Ring> rings = new ArrayList<>();
    boolean restarted = restartAt < 0;
    for (int t = 0; t <= 2100; t++) {
      clock[0] = t * 1000L;
      double along = Math.min(LINE.length(), 10.0 * t);
      if (!restarted && along >= restartAt) {
        engine = restart(engine, clock, TWO_KM, EngineOptions.defaults());
        restarted = true;
      }
      LatLng p = AccuracySimulation.gaussianOffset(LINE.pointAt(along), 8, noise);
      engine.handleFix(new Fix(p.lat(), p.lng(), 12, 10, Double.NaN, clock[0]), clock[0]);
      engine.tick(clock[0]);
      AlarmReason ringing = engine.snapshot(clock[0]).ringing();
      if (ringing != null) {
        rings.add(new Ring(ringing, LINE.length() - along, t));
        engine.acknowledge();
      }
      if (along >= LINE.length()) break;
    }
    return rings;
  }

  @Test
  void aRestartMidRideRingsAtTheSamePlace() {
    List<Ring> plain = drive(-1);
    List<Ring> restarted = drive(12_000);
    assertEquals(List.of(AlarmReason.DISTANCE, AlarmReason.ARRIVAL), plain.stream().map(Ring::reason).toList());
    assertEquals(List.of(AlarmReason.DISTANCE, AlarmReason.ARRIVAL), restarted.stream().map(Ring::reason).toList());
    double a = plain.get(0).left();
    double b = restarted.get(0).left();
    // Within GPS noise of the 2 km point, like the ride without a restart.
    assertTrue(b <= 2020 && b > 1950, "rang with " + b + " m left");
    assertEquals(a, b, 15, "the restart moved the alarm");
  }

  @Test
  void anAlarmThatAlreadyRangDoesNotRingAgainAfterARestart() {
    // Restart 1.5 km out: the 2 km alarm rang (and was answered) before it.
    List<Ring> rings = drive(18_500);
    assertEquals(List.of(AlarmReason.DISTANCE, AlarmReason.ARRIVAL), rings.stream().map(Ring::reason).toList());
  }

  /** Fixes until 5 km are left, then the screen locks; returns the second the alarm rings. */
  static long quietRide(boolean restart) {
    long[] clock = {0};
    TripEngine engine = new TripEngine(LINE.end(), TWO_KM, ROUTER, () -> clock[0], EngineOptions.defaults(), null);
    for (int t = 0; t <= 1500; t++) {
      clock[0] = t * 1000L;
      engine.handleFix(Fix.at(LINE.pointAt(10.0 * t), 8, 10, clock[0]), clock[0]);
      engine.tick(clock[0]);
    }
    for (int t = 1501; t <= 2100; t++) {
      clock[0] = t * 1000L;
      if (restart && t == 1520) {
        // Saved at 1520 s, the server is down for 40 s, then the restored trip carries on.
        Map<String, Object> saved = Json.object(Json.parse(Json.stringify(engine.saveState())));
        engine.dispose();
        clock[0] = 1560_000L;
        t = 1560;
        engine = TripEngine.restore(saved, LINE.end(), TWO_KM, ROUTER, () -> clock[0], EngineOptions.defaults());
      }
      engine.tick(clock[0]);
      if (engine.snapshot(clock[0]).ringing() != null) return t;
    }
    return -1;
  }

  @Test
  void aLockedPhonesAlarmStillRingsOnTimeAcrossARestart() {
    long plain = quietRide(false);
    long restarted = quietRide(true);
    assertTrue(plain > 0 && restarted > 0, "both rang");
    assertEquals(plain, restarted, 2, "the restart changed when it rang");
    double trulyLeft = LINE.length() - 10.0 * restarted;
    assertTrue(trulyLeft >= 2000, "never late: rang with " + trulyLeft + " m truly left");
  }

  @Test
  void aSnoozeSurvivesARestart() {
    long[] clock = {0};
    TripEngine engine = new TripEngine(LINE.end(), TWO_KM, ROUTER, () -> clock[0], EngineOptions.defaults(), null);
    int t = 0;
    for (; engine.snapshot(clock[0]).ringing() == null; t++) {
      clock[0] = t * 1000L;
      engine.handleFix(Fix.at(LINE.pointAt(5.0 * t), 8, 5, clock[0]), clock[0]);
    }
    engine.snooze(clock[0]);
    engine = restart(engine, clock, TWO_KM, EngineOptions.defaults());
    long snoozedAt = clock[0];
    AlarmReason again = null;
    for (; again == null && clock[0] - snoozedAt <= 3 * 60_000; t++) {
      clock[0] = t * 1000L;
      engine.handleFix(Fix.at(LINE.pointAt(Math.min(LINE.length() - 200, 5.0 * t)), 8, 5, clock[0]), clock[0]);
      engine.tick(clock[0]);
      again = engine.snapshot(clock[0]).ringing();
    }
    assertEquals(AlarmReason.SNOOZE, again);
    assertEquals(120_000, clock[0] - snoozedAt, 2000, "rang again when the 2-minute snooze ended");
  }

  @Test
  void aTripWithoutAFixYetComesBackWaitingForOne() {
    long[] clock = {0};
    TripEngine engine = new TripEngine(LINE.end(), TWO_KM, ROUTER, () -> clock[0], EngineOptions.defaults(), null);
    engine = restart(engine, clock, TWO_KM, EngineOptions.defaults());
    assertEquals(TripPhase.LOCATING, engine.snapshot(0).phase());
    engine.handleFix(Fix.at(LINE.start(), 10, Double.NaN, 0), 0);
    TripSnapshot s = engine.snapshot(0);
    assertEquals(TripPhase.TRACKING, s.phase());
    assertEquals(LINE.length(), s.remaining(), 15);
  }

  @Test
  void aRestoredRoadTripFetchesAFreshRouteAndTheWatchingPhoneSeesIt() {
    long[] clock = {0};
    TripEngine engine = new TripEngine(LINE.end(), TWO_KM, ROUTER, () -> clock[0], EngineOptions.defaults(), null);
    for (int t = 0; t <= 300; t++) {
      clock[0] = t * 1000L;
      engine.handleFix(Fix.at(LINE.pointAt(10.0 * t), 8, 10, clock[0]), clock[0]);
    }
    TripSnapshot before = engine.snapshot(clock[0]);
    TripEngine restored = restart(engine, clock, TWO_KM, EngineOptions.defaults());
    TripSnapshot after = restored.snapshot(clock[0]);
    assertEquals(TripPhase.TRACKING, after.phase());
    assertEquals(before.remaining(), after.remaining(), 15);
    assertTrue(after.routeVersion() > before.routeVersion(), "a new route version, so the phone downloads it");
    assertNotNull(after.route());
  }

  @Test
  void aTrainTripComesBackOnItsStraightLine() {
    long[] clock = {0};
    EngineOptions rail = EngineOptions.forMode(TravelMode.RAIL);
    TripEngine engine = new TripEngine(LINE.end(), TWO_KM, ROUTER, () -> clock[0], rail, null);
    for (int t = 0; t <= 120; t++) {
      clock[0] = t * 1000L;
      engine.handleFix(Fix.at(LINE.pointAt(20.0 * t), 15, 20, clock[0]), clock[0]);
    }
    TripSnapshot before = engine.snapshot(clock[0]);
    TripSnapshot after = restart(engine, clock, TWO_KM, rail).snapshot(clock[0]);
    assertEquals(TripPhase.TRACKING, after.phase());
    assertEquals(RouteData.Kind.DIRECT, after.route().kind());
    assertEquals(before.remaining(), after.remaining(), 1);
  }
}
