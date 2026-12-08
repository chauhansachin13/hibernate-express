package com.hibernateexpress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hibernateexpress.geo.LatLng;
import com.hibernateexpress.route.RouteLine;
import com.hibernateexpress.sim.AccuracySimulation;
import com.hibernateexpress.trip.AlarmReason;
import com.hibernateexpress.trip.AlarmResult;
import com.hibernateexpress.trip.AlarmSettings;
import com.hibernateexpress.trip.EngineOptions;
import com.hibernateexpress.trip.Fix;
import com.hibernateexpress.trip.TripEngine;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The opt-in alarm results are worked out afterwards from the phone's own GPS. Here the truth is
 * known (a simulated bus), so we can check those after-the-fact numbers against it.
 */
class AlarmResultsTest {

  static final RouteLine LINE = RestartTest.LINE;

  /** The true error of each alarm (what the simulation knows) and the measured results. */
  record Ride(Map<String, Double> truth, List<AlarmResult> measured) {

    AlarmResult measured(String rule) {
      return measured.stream().filter(r -> r.rule().equals(rule)).findFirst().orElse(null);
    }
  }

  /**
   * A bus at {@code speed} m/s down the 20 km line with a noisy fix every {@code every} seconds,
   * except while {@code gapFrom..gapTo} metres are left.
   */
  static Ride ride(AlarmSettings settings, boolean measure, double speed, int every, double noiseM, double gapFrom, double gapTo) {
    long[] clock = {0};
    Random random = new Random(7);
    TripEngine engine = new TripEngine(LINE.end(), settings, RestartTest.ROUTER, () -> clock[0], EngineOptions.defaults(), null);
    if (measure) engine.measureAlarms();
    Map<String, Double> truth = new HashMap<>();
    List<AlarmResult> measured = new ArrayList<>();
    for (int t = 0; t <= 2400; t++) {
      clock[0] = t * 1000L;
      double along = Math.min(LINE.length(), speed * t);
      double left = LINE.length() - along;
      boolean inGap = left <= gapFrom && left > gapTo;
      if (t % every == 0 && !inGap) {
        LatLng p = AccuracySimulation.gaussianOffset(LINE.pointAt(along), noiseM, random);
        engine.handleFix(new Fix(p.lat(), p.lng(), Math.max(5, noiseM * 1.5), speed, Double.NaN, clock[0]), clock[0]);
      }
      engine.tick(clock[0]);
      AlarmReason ringing = engine.snapshot(clock[0]).ringing();
      if (ringing != null) {
        switch (ringing) {
          case DISTANCE -> truth.put("distance", left - settings.distanceM());
          case TIME -> truth.put("time", left / speed - settings.timeSec());
          case ARRIVAL -> truth.put("arrival", left - EngineOptions.defaults().arrivalRadiusM());
          default -> {}
        }
        engine.acknowledge();
      }
      measured.addAll(engine.takeResults());
      if (along >= LINE.length()) break;
    }
    return new Ride(truth, measured);
  }

  @Test
  void aDistanceAlarmIsMeasuredWithinGpsNoiseOfTheTruth() {
    Ride r = ride(AlarmSettings.of(2000, 0), true, 10, 5, 10, -1, -1);
    AlarmResult d = r.measured("distance");
    assertTrue(d != null && r.truth().containsKey("distance"), "measured " + r.measured());
    assertEquals(r.truth().get("distance"), d.error(), 25, "measured vs true error (m)");
    assertEquals(2000, d.target());
    assertEquals("road", d.mode());
    AlarmResult a = r.measured("arrival");
    assertTrue(a != null, "arrival measured too");
    assertEquals(r.truth().get("arrival"), a.error(), 25, "measured vs true arrival error (m)");
  }

  @Test
  void aTimeAlarmIsJudgedWhenTheBusReachesTheStop() {
    // 10 m/s with a 5-minute alarm: it rings about 3 km out, before the 500 m distance rule.
    Ride r = ride(AlarmSettings.of(500, 5), true, 10, 2, 8, -1, -1);
    AlarmResult time = r.measured("time");
    assertTrue(time != null && r.truth().containsKey("time"), "measured " + r.measured());
    assertEquals(300, time.target());
    assertEquals(r.truth().get("time"), time.error(), 10, "measured vs true error (s)");
  }

  @Test
  void aRingInsideALongGpsGapIsNotGuessed() {
    // No fix between 2.4 km and 1.4 km left (100 s): the 2 km alarm rings by counting on, and
    // with nothing near the ring to check it against, no distance result is made up.
    Ride r = ride(AlarmSettings.of(2000, 0), true, 10, 1, 5, 2400, 1400);
    assertTrue(r.truth().containsKey("distance"), "it still rang");
    assertEquals(null, r.measured("distance"));
    assertTrue(r.measured("arrival") != null, "later alarms are still measured");
  }

  @Test
  void nothingIsMeasuredUnlessTheRiderAgreed() {
    Ride r = ride(AlarmSettings.of(2000, 0), false, 10, 5, 10, -1, -1);
    assertTrue(r.truth().containsKey("distance"));
    assertTrue(r.measured().isEmpty());
  }

  @Test
  void manyNoisyRidesAgreeWithTheTruthOnAverage() {
    // Stop-and-go is the hard case: the bus may sit at a signal between two fixes.
    double worst = 0;
    double sum = 0;
    int n = 0;
    for (int seed = 0; seed < 20; seed++) {
      long[] clock = {0};
      Random random = new Random(seed);
      TripEngine engine = new TripEngine(LINE.end(), AlarmSettings.of(2000, 0), RestartTest.ROUTER, () -> clock[0], EngineOptions.defaults(), null);
      engine.measureAlarms();
      double along = 0;
      Double truth = null;
      List<AlarmResult> measured = new ArrayList<>();
      for (int t = 0; t <= 4000 && along < LINE.length(); t++) {
        clock[0] = t * 1000L;
        if (t % 3 == 0) {
          LatLng p = AccuracySimulation.gaussianOffset(LINE.pointAt(along), 10, random);
          engine.handleFix(new Fix(p.lat(), p.lng(), 15, Double.NaN, Double.NaN, clock[0]), clock[0]);
        }
        engine.tick(clock[0]);
        if (engine.snapshot(clock[0]).ringing() == AlarmReason.DISTANCE && truth == null) truth = LINE.length() - along - 2000;
        measured.addAll(engine.takeResults());
        along = Math.min(LINE.length(), along + AccuracySimulation.STOP_AND_GO.speed(t, LINE.length() - along));
      }
      AlarmResult d = measured.stream().filter(x -> x.rule().equals("distance")).findFirst().orElseThrow();
      double diff = d.error() - truth;
      worst = Math.max(worst, Math.abs(diff));
      sum += diff;
      n++;
    }
    assertTrue(worst <= 40, "worst measured-vs-true difference " + worst + " m");
    assertTrue(Math.abs(sum / n) <= 10, "no lean either way: mean difference " + sum / n + " m");
  }
}
