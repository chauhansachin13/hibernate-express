package com.hibernateexpress.trip;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Measures each alarm of a real ride after the fact, as the accuracy simulation does with its
 * known truth, for riders who agreed to share it.
 *
 * <p>When an alarm rings, the true distance left at that moment isn't known yet. It is worked out
 * from the GPS fixes just before and just after the ring (both matched to the planned road),
 * interpolated to the moment it rang. A time alarm is judged once the bus reaches the stop: the
 * moment the road distance left drops to the arrival radius, plus that last stretch at the speed
 * of the minute before. Fixes are held here in memory only, for a minute and a half at most.
 */
final class AlarmRecorder {

  /** A wider gap between the fixes around a ring leaves the true position too uncertain to judge. */
  static final long MAX_GAP_MS = 30_000;
  /** A time alarm whose stop isn't reached within this long is dropped. */
  static final long MAX_WAIT_MS = 3 * 3600_000L;
  /** Recent fixes kept for the speed over the last minute before the stop. */
  private static final long KEEP_MS = 90_000;
  private static final long SPEED_WINDOW_MS = 60_000;

  /** Road metres left at engine time t, from a fix that matched the planned route. */
  private record Sample(long t, double remaining, double accuracy, int routeVersion) {}

  /** A distance or arrival alarm that rang after fix {@code before}, waiting for the next fix. */
  private record Pending(String rule, double target, long ringAt, Sample before) {}

  /** A time alarm waiting for the bus to reach the stop. */
  private record PendingTime(double target, long ringAt, double gapSec, double accuracy) {}

  private final String mode;
  private final double arrivalRadius;
  private final Deque<Sample> recent = new ArrayDeque<>();
  private final List<Pending> waiting = new ArrayList<>();
  private final List<PendingTime> waitingTime = new ArrayList<>();
  private final List<AlarmResult> done = new ArrayList<>();

  AlarmRecorder(TravelMode mode, double arrivalRadius) {
    this.mode = mode.json();
    this.arrivalRadius = arrivalRadius;
  }

  /**
   * One GPS fix's distance left. {@code trusted} is false when the fix was off the planned road or
   * the distance was only a straight-line guess: the truth around it is unknown, so alarms waiting
   * on it can't be judged.
   */
  void sample(long t, double remaining, boolean trusted, double accuracy, int routeVersion) {
    Sample last = recent.peekLast();
    boolean usable = trusted && Double.isFinite(remaining);
    if (!usable || (last != null && last.routeVersion() != routeVersion)) {
      waiting.clear();
      recent.clear();
      last = null;
      if (!usable) return;
    }
    if (last != null && t <= last.t()) return;

    // Distance and arrival alarms that rang since the last fix: interpolate to the moment they rang.
    for (Pending p : waiting) {
      long span = t - p.before().t();
      if (span > MAX_GAP_MS) continue;
      double f = (p.ringAt() - p.before().t()) / (double) span;
      double truth = p.before().remaining() + (remaining - p.before().remaining()) * f;
      done.add(new AlarmResult(
          mode, p.rule(), p.target(), truth - p.target(), span / 1000.0, Math.max(p.before().accuracy(), accuracy)));
    }
    waiting.clear();

    // Time alarms: has the bus just reached the stop's arrival radius?
    if (!waitingTime.isEmpty()
        && last != null
        && last.remaining() > arrivalRadius
        && remaining <= arrivalRadius
        && t - last.t() <= MAX_GAP_MS) {
      double f = (last.remaining() - arrivalRadius) / (last.remaining() - remaining);
      double reachedAt = last.t() + f * (t - last.t());
      Sample from = null;
      for (Sample s : recent) {
        if (s.t() >= reachedAt - SPEED_WINDOW_MS) {
          from = s;
          break;
        }
      }
      double seconds = from != null ? (reachedAt - from.t()) / 1000.0 : 0;
      double speed = seconds >= 10 ? (from.remaining() - arrivalRadius) / seconds : Double.NaN;
      if (speed >= 1) {
        double stopAt = reachedAt + arrivalRadius / speed * 1000;
        for (PendingTime p : waitingTime) {
          done.add(new AlarmResult(mode, "time", p.target(), (stopAt - p.ringAt()) / 1000.0 - p.target(), p.gapSec(), p.accuracy()));
        }
      }
      waitingTime.clear();
    }
    waitingTime.removeIf(p -> t - p.ringAt() > MAX_WAIT_MS);

    recent.addLast(new Sample(t, remaining, accuracy, routeVersion));
    while (recent.size() > 1 && recent.peekFirst().t() < t - KEEP_MS) recent.pollFirst();
  }

  /** An alarm rang at engine time {@code now}. A snooze ringing again isn't a new measurement. */
  void ring(AlarmReason reason, AlarmReason approachRule, AlarmSettings settings, long now) {
    if (reason == AlarmReason.SNOOZE) return;
    if (reason == AlarmReason.ARRIVAL) {
      atRing("arrival", arrivalRadius, now);
    } else if (approachRule == AlarmReason.TIME) {
      Sample last = recent.peekLast();
      if (last == null || now < last.t()) return;
      waitingTime.add(new PendingTime(settings.timeSec(), now, (now - last.t()) / 1000.0, last.accuracy()));
    } else {
      atRing("distance", settings.distanceM(), now);
    }
  }

  private void atRing(String rule, double target, long now) {
    Sample last = recent.peekLast();
    if (last == null || now < last.t()) return;
    if (now == last.t()) {
      done.add(new AlarmResult(mode, rule, target, last.remaining() - target, 0, last.accuracy()));
    } else {
      waiting.add(new Pending(rule, target, now, last));
    }
  }

  /** Results measured since the last call. */
  List<AlarmResult> take() {
    List<AlarmResult> out = List.copyOf(done);
    done.clear();
    return out;
  }
}
