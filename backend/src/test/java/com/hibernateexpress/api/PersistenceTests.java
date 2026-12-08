package com.hibernateexpress.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hibernateexpress.geo.Geo;
import com.hibernateexpress.geo.LatLng;
import com.hibernateexpress.json.Json;
import com.hibernateexpress.push.WebPush;
import com.hibernateexpress.push.WebPushTest;
import com.hibernateexpress.route.RouteLine;
import com.hibernateexpress.store.Database;
import com.hibernateexpress.store.Sealer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Trips kept in a database across server restarts, through the real HTTP API: the same tests run
 * on an in-memory database and, when one is configured, on a real PostgreSQL.
 */
abstract class PersistenceTests {

  /** The database a new server uses; every call reaches the same stored data. */
  abstract Database open() throws Exception;

  final AtomicLong clock = new AtomicLong(1_800_000_000_000L);
  final Sealer sealer = Sealer.fromBase64(Sealer.newKey());
  final WebPush vapid = WebPush.generate(ApiServer.PUSH_SUBJECT);
  final List<HttpRequest> pushes = new CopyOnWriteArrayList<>();
  final List<Long> pushedAt = new CopyOnWriteArrayList<>();
  final HttpClient http = HttpClient.newHttpClient();
  final List<ApiServer> running = new ArrayList<>();

  ApiServer start(Sealer key) throws Exception {
    ApiServer s = new ApiServer(
        new InetSocketAddress("127.0.0.1", 0),
        new Services(ApiServerTest.ROUTER, ApiServerTest.GEOCODER, clock::get),
        null,
        "*",
        vapid,
        request -> {
          pushes.add(request);
          pushedAt.add(clock.get());
          return CompletableFuture.completedFuture(201);
        },
        null,
        open(),
        key);
    s.start();
    running.add(s);
    return s;
  }

  /** A restart: the server saves everything and goes away. */
  void stop(ApiServer s) {
    running.remove(s);
    s.stop();
  }

  @AfterEach
  void stopAll() {
    new ArrayList<>(running).forEach(this::stop);
  }

  record Reply(int status, Map<String, Object> json) {}

  Reply call(ApiServer s, String method, String path, Object body) throws Exception {
    HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + s.port() + path));
    if (body != null) {
      b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(Json.stringify(body)));
    } else {
      b.method(method, HttpRequest.BodyPublishers.noBody());
    }
    HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    return new Reply(res.statusCode(), res.body().startsWith("{") ? Json.object(Json.parse(res.body())) : Map.of());
  }

  String createTrip(ApiServer s, double kmOut, boolean shareResults) throws Exception {
    LatLng origin = Geo.destinationPoint(ApiServerTest.DEST, 200, kmOut * 1000);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("destination", ApiServerTest.destination());
    body.put("settings", ApiServerTest.settings(2000, 0));
    body.put("origin", Map.of("lat", origin.lat(), "lng", origin.lng()));
    if (shareResults) body.put("shareResults", true);
    Reply created = call(s, "POST", "/api/trips", body);
    assertEquals(200, created.status());
    assertEquals(shareResults, created.json().get("shareResults"));
    return (String) created.json().get("tripId");
  }

  static RouteLine road(double kmOut) {
    LatLng origin = Geo.destinationPoint(ApiServerTest.DEST, 200, kmOut * 1000);
    return new RouteLine(ApiServerTest.ROUTER.route(origin, ApiServerTest.DEST).join().points());
  }

  /** One GPS fix from the phone, 10 s after the last one. */
  Map<String, Object> fix(ApiServer s, String id, LatLng p, double speed) throws Exception {
    clock.addAndGet(10_000);
    Map<String, Object> fix = Map.of("lat", p.lat(), "lng", p.lng(), "accuracy", 8, "speed", speed, "timestamp", clock.get());
    Reply r = call(s, "POST", "/api/trips/" + id + "/fixes", Map.of("sentAt", clock.get(), "fixes", List.of(fix)));
    assertEquals(200, r.status(), "fix answered " + r.json());
    return r.json();
  }

  @Test
  void aRestartKeepsTheRideItsShareLinkAndItsAlarm() throws Exception {
    ApiServer a = start(sealer);
    assertEquals("on", call(a, "GET", "/api/health", null).json().get("database"));
    String id = createTrip(a, 9, true);
    String token = (String) call(a, "POST", "/api/trips/" + id + "/share", null).json().get("token");
    RouteLine road = road(9);
    double along = 0;
    for (; along <= 3000; along += 100) fix(a, id, road.pointAt(along), 10);
    stop(a);

    // What the database holds: one row, under a hash of the id, nothing readable in it.
    try (Database db = open()) {
      List<Database.SavedTrip> rows = db.loadTrips();
      assertEquals(1, rows.size());
      assertEquals(TripStore.key(id), rows.get(0).key());
      assertNotEquals(id, rows.get(0).key());
      String raw = new String(rows.get(0).state(), StandardCharsets.ISO_8859_1);
      for (String secret : List.of(id, token, "NIT Warangal", "Warangal", "17.98")) {
        assertFalse(raw.contains(secret), "stored readable: " + secret);
      }
    }

    clock.addAndGet(30_000); // the new server comes up half a minute later
    ApiServer b = start(sealer);
    Reply trip = call(b, "GET", "/api/trips/" + id, null);
    assertEquals(200, trip.status(), "the trip came back");
    assertEquals(true, trip.json().get("shared"));
    Reply watched = call(b, "GET", "/api/watch/" + token, null);
    assertEquals(200, watched.status(), "the share link still works");
    assertEquals("NIT Warangal", Json.object(watched.json().get("stop")).get("name"));

    String ring = null;
    double ringLeft = Double.NaN;
    for (; along <= road.length() && ring == null; along += 100) {
      Map<String, Object> s = fix(b, id, road.pointAt(along), 10);
      if (s.get("ringing") != null) {
        ring = (String) s.get("ringing");
        ringLeft = road.length() - along;
      }
    }
    assertEquals("distance", ring);
    assertTrue(ringLeft <= 2000 && ringLeft > 1800, "rang with " + ringLeft + " m left");

    // The rider agreed to share results: the alarm's error is stored, without anything personal.
    b.saveNow();
    Map<String, Object> accuracy = call(b, "GET", "/api/accuracy", null).json();
    assertEquals(true, accuracy.get("stored"));
    Map<String, Object> distance = Json.object(((List<?>) accuracy.get("rules")).get(0));
    assertEquals("distance", distance.get("rule"));
    assertEquals(1.0, distance.get("count"));
    // A fix only every 100 m here, so it can ring up to 100 m late; the measurement must say so.
    assertEquals(ringLeft - 2000, (Double) distance.get("median"), 5, "measured vs true error (m)");

    // The rider gets off: the trip is deleted; a note stays for whoever was watching.
    call(b, "POST", "/api/trips/" + id + "/ack", null);
    assertEquals(200, call(b, "DELETE", "/api/trips/" + id, null).status());
    b.saveNow();
    try (Database db = open()) {
      assertTrue(db.loadTrips().isEmpty(), "an ended trip leaves no row");
      assertEquals(1, db.loadNotes().size());
    }
    stop(b);
    ApiServer c = start(sealer);
    Map<String, Object> note = call(c, "GET", "/api/watch/" + token, null).json();
    assertEquals("ended", note.get("state"));
    assertEquals("NIT Warangal", Json.object(note.get("stop")).get("name"));
    assertEquals(404, call(c, "GET", "/api/trips/" + id, null).status());
  }

  @Test
  void aLockedPhoneGetsItsAlarmEvenIfTheServerRestartsMeanwhile() throws Exception {
    ApiServer a = start(sealer);
    String id = createTrip(a, 8, false);
    call(a, "POST", "/api/trips/" + id + "/push", Map.of(
        "endpoint", "https://fcm.googleapis.com/fcm/send/test-phone",
        "keys", Map.of("p256dh", WebPushTest.UA_PUBLIC, "auth", WebPushTest.AUTH)));
    RouteLine road = road(8);
    long start = clock.get();
    // Two minutes of GPS at 15 m/s, then the screen locks 6.2 km from the stop.
    for (int t = 0; t <= 120; t += 2) {
      clock.set(start + t * 1000L);
      LatLng p = road.pointAt(15.0 * t);
      Map<String, Object> fix = Map.of("lat", p.lat(), "lng", p.lng(), "accuracy", 8, "speed", 15, "timestamp", clock.get());
      call(a, "POST", "/api/trips/" + id + "/fixes", Map.of("sentAt", clock.get(), "fixes", List.of(fix)));
    }
    for (int t = 122; t <= 150; t += 2) {
      clock.set(start + t * 1000L);
      a.pushTick();
    }
    // A deploy: this server stops at 150 s, the new one is up 30 s later.
    stop(a);
    clock.set(start + 180_000);
    ApiServer b = start(sealer);
    for (int t = 182; t <= 600 && pushedAt.isEmpty(); t += 2) {
      clock.set(start + t * 1000L);
      b.pushTick();
    }
    assertEquals(1, pushedAt.size(), "pushed once");
    double trulyLeft = road.length() - 15.0 * (pushedAt.get(0) - start) / 1000.0;
    assertTrue(trulyLeft >= 2000 && trulyLeft <= 2900, "rang with " + trulyLeft + " m truly left");
    // The notification's buttons still reach the trip: the push names the same trip.
    KeyPair phone = WebPush.keyPair(WebPush.b64d(WebPushTest.UA_PUBLIC), WebPush.b64d(WebPushTest.UA_PRIVATE));
    byte[] body = WebPushTest.decrypt(ApiServerTest.bodyOf(pushes.get(0)), phone, WebPush.b64d(WebPushTest.AUTH));
    assertEquals(id, Json.object(Json.parse(new String(body, StandardCharsets.UTF_8))).get("tripId"));
    assertEquals(200, call(b, "POST", "/api/trips/" + id + "/ack", null).status());
  }

  @Test
  void demoRidesAndRidersWhoDidNotAgreeLeaveNoResults() throws Exception {
    ApiServer a = start(sealer);
    Map<String, Object> demo = new LinkedHashMap<>();
    demo.put("destination", ApiServerTest.destination());
    demo.put("settings", ApiServerTest.settings(2000, 0));
    demo.put("demo", true);
    demo.put("shareResults", true);
    assertEquals(false, call(a, "POST", "/api/trips", demo).json().get("shareResults"), "a demo ride is never measured");
    String id = createTrip(a, 4, false);
    RouteLine road = road(4);
    boolean rang = false;
    for (double along = 0; along <= road.length() && !rang; along += 100) {
      rang = fix(a, id, road.pointAt(along), 10).get("ringing") != null;
    }
    assertTrue(rang);
    a.saveNow();
    try (Database db = open()) {
      assertEquals(1, db.loadTrips().size(), "only the live ride is kept");
      assertTrue(db.accuracy().isEmpty(), "no results without the rider's yes");
    }
  }

  @Test
  void rowsSealedWithAnotherKeyAreDroppedNotFatal() throws Exception {
    ApiServer a = start(sealer);
    String id = createTrip(a, 5, false);
    stop(a);
    ApiServer b = start(Sealer.fromBase64(Sealer.newKey()));
    assertEquals(200, call(b, "GET", "/api/health", null).status());
    assertEquals(404, call(b, "GET", "/api/trips/" + id, null).status());
    try (Database db = open()) {
      assertTrue(db.loadTrips().isEmpty(), "a row nobody can open is deleted");
    }
  }

  @Test
  void tripsIdleForHoursDoNotComeBack() throws Exception {
    ApiServer a = start(sealer);
    String id = createTrip(a, 5, false);
    stop(a);
    clock.addAndGet(4 * 3600_000L);
    ApiServer b = start(sealer);
    assertEquals(404, call(b, "GET", "/api/trips/" + id, null).status());
  }
}
