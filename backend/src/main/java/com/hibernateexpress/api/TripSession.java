package com.hibernateexpress.api;

import com.hibernateexpress.external.Place;
import com.hibernateexpress.json.Json;
import com.hibernateexpress.push.PushSubscription;
import com.hibernateexpress.sim.RideSimulator;
import com.hibernateexpress.trip.AlarmReason;
import com.hibernateexpress.trip.EngineOptions;
import com.hibernateexpress.trip.RouteProvider;
import com.hibernateexpress.trip.TripEngine;
import com.hibernateexpress.trip.TripSnapshot;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** One rider's trip on the server: the engine plus, for demo rides, the simulated bus. */
public final class TripSession {

  private final TripEngine engine;
  private final Place destination;
  private final TripSettings settings;
  private final RideSimulator simulator;
  private final long createdAt;
  /** The rider agreed to share how early or late the alarms rang: anonymous, and off unless asked. */
  private final boolean shareResults;
  private volatile long lastSeen;

  public TripSession(TripEngine engine, Place destination, TripSettings settings, RideSimulator simulator, long createdAt) {
    this(engine, destination, settings, simulator, createdAt, false);
  }

  public TripSession(
      TripEngine engine, Place destination, TripSettings settings, RideSimulator simulator, long createdAt, boolean shareResults) {
    this.engine = engine;
    this.destination = destination;
    this.settings = settings;
    this.simulator = simulator;
    this.createdAt = createdAt;
    this.lastSeen = createdAt;
    // A demo ride is simulated: nothing real to measure.
    this.shareResults = shareResults && simulator == null;
    if (this.shareResults) engine.measureAlarms();
  }

  public TripEngine engine() {
    return engine;
  }

  public Place destination() {
    return destination;
  }

  public TripSettings settings() {
    return settings;
  }

  public boolean isDemo() {
    return simulator != null;
  }

  public double timeScale() {
    return simulator != null ? simulator.timeScale() : 1;
  }

  public long createdAt() {
    return createdAt;
  }

  public long lastSeen() {
    return lastSeen;
  }

  /** Whether this rider agreed to share anonymous alarm results. */
  public boolean sharesResults() {
    return shareResults;
  }

  // ------------------------------------------------- sharing: a link that can only watch

  private volatile String shareToken;

  /** The token of the link the rider shared, or null while the trip is private. */
  public String shareToken() {
    return shareToken;
  }

  void setShareToken(String token) {
    shareToken = token;
  }

  void touch(long wall) {
    lastSeen = wall;
  }

  // ------------------------------------------------- push: the alarm with the screen off

  /** Repeat an unanswered alarm this often, this many times, like an alarm clock. */
  static final long PUSH_REPEAT_MS = 30_000;
  static final int MAX_PUSHES = 8;

  private volatile PushSubscription push;
  private AlarmReason pushedFor;
  private int pushCount;
  private long lastPushAt;

  public PushSubscription push() {
    return push;
  }

  public void setPush(PushSubscription subscription) {
    push = subscription;
  }

  /** The push service says the subscription is gone (404/410): stop trying it. */
  public void dropPush(PushSubscription subscription) {
    if (push == subscription) push = null;
  }

  /**
   * Whether to send the alarm as a push now: a new alarm at once, the same one again every 30 s
   * until it is answered (eight times at most). Answering ("I'm awake") or a snooze resets it.
   */
  synchronized boolean pushDue(AlarmReason ringing, long wall) {
    if (ringing == null) {
      pushedFor = null;
      pushCount = 0;
      return false;
    }
    if (ringing != pushedFor) {
      pushedFor = ringing;
      pushCount = 1;
      lastPushAt = wall;
      return true;
    }
    if (pushCount >= MAX_PUSHES || wall - lastPushAt < PUSH_REPEAT_MS) return false;
    pushCount++;
    lastPushAt = wall;
    return true;
  }

  /** Engine time matching {@code wall}: the wall clock, or the simulated clock for demo rides. */
  public synchronized long now(long wall) {
    return simulator == null ? wall : simulator.advanceTo(wall, engine);
  }

  /** Brings the trip up to date (between-fix estimation, GPS loss, snooze) and snapshots it. */
  public synchronized TripSnapshot refresh(long wall) {
    long now = now(wall);
    engine.tick(now);
    return engine.snapshot(now);
  }

  // ------------------------------------------------- surviving a server restart

  /** Everything needed to carry this trip on after a server restart (demo rides are never kept). */
  synchronized Map<String, Object> save(String id) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("v", 1);
    m.put("id", id);
    m.put("destination", destination.toJson());
    m.put("settings", settings.toJson());
    m.put("shareResults", shareResults);
    m.put("createdAt", createdAt);
    m.put("lastSeen", lastSeen);
    if (shareToken != null) m.put("shareToken", shareToken);
    PushSubscription sub = push;
    if (sub != null) m.put("push", sub.toJson());
    if (pushedFor != null) {
      m.put("pushedFor", pushedFor.json());
      m.put("pushCount", pushCount);
      m.put("lastPushAt", lastPushAt);
    }
    m.put("engine", engine.saveState());
    return m;
  }

  /** A trip saved by {@link #save}, carried on by a fresh engine (its id is in the map). */
  static TripSession restore(Map<String, Object> m, RouteProvider router, LongSupplier wallClock) {
    Place destination = ApiServer.place(Json.object(m.get("destination")));
    TripSettings settings = TripSettings.fromJson(Json.object(m.get("settings")));
    TripEngine engine = TripEngine.restore(
        Json.object(m.get("engine")),
        destination.position(),
        settings.alarm(),
        router,
        wallClock,
        EngineOptions.forMode(settings.mode()));
    long createdAt = (long) Json.number(m, "createdAt", 0);
    TripSession session =
        new TripSession(engine, destination, settings, null, createdAt, Json.bool(m, "shareResults", false));
    session.lastSeen = (long) Json.number(m, "lastSeen", createdAt);
    session.shareToken = Json.string(m, "shareToken", null);
    Map<String, Object> sub = Json.object(m.get("push"));
    if (!sub.isEmpty()) session.push = PushSubscription.parse(sub);
    synchronized (session) {
      session.pushedFor = AlarmReason.fromJson(Json.string(m, "pushedFor", null));
      session.pushCount = (int) Json.number(m, "pushCount", 0);
      session.lastPushAt = (long) Json.number(m, "lastPushAt", 0);
    }
    return session;
  }
}
