import com.hibernateexpress.geo.Geo;
import com.hibernateexpress.geo.LatLng;
import com.hibernateexpress.json.Json;
import com.hibernateexpress.route.Polyline;
import com.hibernateexpress.route.RouteLine;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Live end-to-end check: real trips against a running Hibernate Express server, in real time, the
 * way a phone drives them. A simulated bus follows a real road route; its GPS fixes (with noise)
 * are posted every few seconds and the trip is polled every second in between. Each trip is also
 * shared, and a "family member" polls the watch link. Reports where the alarm really rang.
 *
 * <p>Like a phone, it rides through short outages: while the server can't be reached (a restart,
 * say) it keeps driving and retries every second, and the report says how long the outage was. A
 * trip or share link that doesn't come back afterwards (404) is a failure.
 *
 * Usage: java -cp backend/target/classes LiveCheck.java http://localhost:8080 [scenario numbers]
 */
public class LiveCheck {

  record Scenario(String name, LatLng from, LatLng to, double kmh, double fixEverySec, double noiseM, double alarmM, int alarmMin,
      double lostBeforeAlarmM, double lostSec) {}

  static final LatLng NIT = new LatLng(17.9837, 79.5307);
  static final LatLng HANAMKONDA_BUS = new LatLng(18.0006, 79.5586);
  static final LatLng KAZIPET = new LatLng(17.9755, 79.5005);

  static final List<Scenario> SCENARIOS = List.of(
      new Scenario("Highway 60 km/h, fix every 1 s, ±10 m, 2 km alarm", NIT, HANAMKONDA_BUS, 60, 1, 10, 2000, 0, -1, 0),
      new Scenario("40 km/h, fix every 5 s (battery saving), ±20 m, 500 m alarm", NIT, HANAMKONDA_BUS, 40, 5, 20, 500, 0, -1, 0),
      new Scenario("60 km/h, GPS lost 70 s just before the alarm point, 2 km alarm", NIT, HANAMKONDA_BUS, 60, 1, 10, 2000, 0, 600, 70),
      // The smallest distance (500 m) with a 5-minute alarm: at 50 km/h the time rule comes first.
      new Scenario("50 km/h, 5-minute alarm, fix every 1 s", KAZIPET, HANAMKONDA_BUS, 50, 1, 10, 500, 5, -1, 0));

  final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
  final String base;
  final List<String> report = new CopyOnWriteArrayList<>();
  final List<String> problems = new CopyOnWriteArrayList<>();

  LiveCheck(String base) {
    this.base = base.replaceAll("/+$", "");
  }

  /** A server answer; status 0 means it couldn't be reached at all. */
  record Reply(int status, Map<String, Object> json) {
    boolean down() {
      return status == 0 || status >= 500;
    }
  }

  Reply call(String method, String path, Object body) throws Exception {
    HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(60));
    if (body != null) b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(Json.stringify(body)));
    else b.method(method, HttpRequest.BodyPublishers.noBody());
    HttpResponse<String> res;
    try {
      res = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    } catch (IOException e) {
      return new Reply(0, Map.of());
    }
    String text = res.body();
    return new Reply(res.statusCode(), text.startsWith("{") ? Json.object(Json.parse(text)) : Map.of());
  }

  static Double num(Map<String, Object> m, String key) {
    return m.get(key) instanceof Number n ? n.doubleValue() : null;
  }

  void run(Scenario sc, long seed) {
    StringBuilder out = new StringBuilder("• " + sc.name() + "\n");
    try {
      Reply route = call("GET", String.format(Locale.ROOT, "/api/route?from=%.6f,%.6f&to=%.6f,%.6f", sc.from().lat(), sc.from().lng(), sc.to().lat(), sc.to().lng()), null);
      if (route.status() != 200) throw new IllegalStateException("route answered " + route.status());
      RouteLine road = new RouteLine(Polyline.decode((String) Json.object(route.json().get("route")).get("polyline")));
      double length = road.length();

      Map<String, Object> dest = new LinkedHashMap<>();
      dest.put("lat", sc.to().lat());
      dest.put("lng", sc.to().lng());
      dest.put("name", "Live check stop");
      dest.put("kind", "bus");
      Map<String, Object> body = new LinkedHashMap<>();
      body.put("destination", dest);
      body.put("settings", Map.of("mode", "road", "distanceM", sc.alarmM(), "timeMin", sc.alarmMin()));
      body.put("origin", Map.of("lat", sc.from().lat(), "lng", sc.from().lng()));
      Reply created = call("POST", "/api/trips", body);
      if (created.status() != 200) throw new IllegalStateException("create answered " + created.status());
      String id = (String) created.json().get("tripId");
      String token = (String) call("POST", "/api/trips/" + id + "/share", null).json().get("token");

      Random random = new Random(seed);
      double speed = sc.kmh() / 3.6;
      long start = System.currentTimeMillis();
      double nextFixAt = 0;
      long nextWatchAt = start + 4000;
      int routeVersion = -1;
      String firstRing = null;
      double ringLeft = Double.NaN;
      double ringEta = Double.NaN;
      double arrivalLeft = Double.NaN;
      int watchChecks = 0;
      double worstWatchGap = 0;
      boolean watchSawRing = false;
      // GPS goes missing from a little before the alarm point, for lostSec seconds.
      double lostFromAlong = sc.lostBeforeAlarmM() > 0 ? length - sc.alarmM() - sc.lostBeforeAlarmM() : Double.NaN;
      long downSince = -1;
      double longestOutage = 0;

      while (true) {
        double t = (System.currentTimeMillis() - start) / 1000.0;
        if (t > length / speed + 120) {
          problems.add(sc.name() + ": no arrival alarm two minutes after the bus reached the stop");
          break;
        }
        double along = Math.min(length, speed * t);
        double left = length - along;
        boolean lost = !Double.isNaN(lostFromAlong) && along >= lostFromAlong && along < lostFromAlong + speed * sc.lostSec();
        Reply reply;
        if (!lost && t >= nextFixAt) {
          nextFixAt = t + sc.fixEverySec();
          LatLng truth = road.pointAt(along);
          LatLng seen = Geo.destinationPoint(truth, random.nextDouble() * 360, Math.abs(random.nextGaussian()) * sc.noiseM() / 2);
          long now = System.currentTimeMillis();
          Map<String, Object> fix = new LinkedHashMap<>();
          fix.put("lat", seen.lat());
          fix.put("lng", seen.lng());
          fix.put("accuracy", sc.noiseM());
          fix.put("speed", speed);
          fix.put("timestamp", now);
          reply = call("POST", "/api/trips/" + id + "/fixes?routeVersion=" + routeVersion, Map.of("sentAt", now, "fixes", List.of(fix)));
        } else {
          reply = call("GET", "/api/trips/" + id + "?routeVersion=" + routeVersion, null);
        }
        if (reply.down()) {
          // Restarting or unreachable: the bus drives on, and the next second tries again.
          if (downSince < 0) downSince = System.currentTimeMillis();
          Thread.sleep(1000);
          continue;
        }
        if (downSince >= 0) {
          longestOutage = Math.max(longestOutage, (System.currentTimeMillis() - downSince) / 1000.0);
          downSince = -1;
        }
        if (reply.status() == 404) {
          problems.add(sc.name() + ": the server lost the trip (404)");
          break;
        }
        Map<String, Object> snap = reply.json();
        if (snap.get("route") != null) routeVersion = num(snap, "routeVersion").intValue();
        // Measure against where the bus is when the answer arrives, not when the question left.
        double leftNow = length - Math.min(length, speed * (System.currentTimeMillis() - start) / 1000.0);
        Object ringing = snap.get("ringing");
        if (ringing != null && firstRing == null && !"arrival".equals(ringing)) {
          firstRing = (String) ringing;
          ringLeft = leftNow;
          ringEta = leftNow / speed;
          call("POST", "/api/trips/" + id + "/ack", null);
        }
        if ("arrival".equals(ringing)) {
          arrivalLeft = leftNow;
          break;
        }
        if (System.currentTimeMillis() >= nextWatchAt) {
          nextWatchAt = System.currentTimeMillis() + 4000;
          Reply watched = call("GET", "/api/watch/" + token + "?routeVersion=-1", null);
          if (!watched.down()) {
            Map<String, Object> watch = watched.json();
            if (!"live".equals(watch.get("state"))) problems.add(sc.name() + ": watch link answered " + watched.status() + " " + watch);
            Double theirs = num(watch, "remaining");
            Double mine = num(snap, "remaining");
            if (theirs != null && mine != null) {
              watchChecks++;
              worstWatchGap = Math.max(worstWatchGap, Math.abs(theirs - mine));
            }
            if (watch.get("ringing") != null || Boolean.TRUE.equals(watch.get("approachFired"))) watchSawRing = true;
            if (watch.containsKey("tripId") || watch.toString().contains(id)) problems.add(sc.name() + ": the watch answer leaked the trip id");
          }
        }
        Thread.sleep(1000);
      }

      call("DELETE", "/api/trips/" + id, null);
      Map<String, Object> over = call("GET", "/api/watch/" + token, null).json();

      out.append(String.format(Locale.ROOT, "    road %.0f m%n", length));
      if (longestOutage > 0) out.append(String.format(Locale.ROOT, "    server unreachable for up to %.0f s during the ride%n", longestOutage));
      if (firstRing == null) {
        problems.add(sc.name() + ": the approach alarm never rang");
        out.append("    approach alarm: NEVER RANG\n");
      } else if (sc.alarmMin() > 0 && "time".equals(firstRing)) {
        double target = sc.alarmMin() * 60.0;
        out.append(String.format(Locale.ROOT, "    %d-min alarm (%s) rang with %.0f s (%d:%02d) and %.0f m of road left → %+.0f s vs %d min%n",
            sc.alarmMin(), firstRing, ringEta, (int) (ringEta / 60), (int) (ringEta % 60), ringLeft, ringEta - target, sc.alarmMin()));
        if (ringEta < target - 20) problems.add(sc.name() + ": time alarm more than 20 s late (" + (int) ringEta + " s left)");
      } else {
        double error = ringLeft - sc.alarmM();
        out.append(String.format(Locale.ROOT, "    %.0f m alarm (%s) rang with %.0f m of road left → %+.0f m %s%n",
            sc.alarmM(), firstRing, ringLeft, error, error >= 0 ? "early" : "LATE"));
        double allowedLate = Math.max(60, speed * sc.fixEverySec() + sc.noiseM());
        if (error < -allowedLate) problems.add(sc.name() + ": alarm " + (int) -error + " m late");
      }
      out.append(String.format(Locale.ROOT, "    arrival alarm rang %.0f m before the stop%n", arrivalLeft));
      out.append(String.format(Locale.ROOT, "    watch link: %d checks, at most %.0f m apart from the rider's own figure, saw the alarm: %s, after the trip: %s%n",
          watchChecks, worstWatchGap, watchSawRing ? "yes" : "NO", over.get("state")));
      if (!watchSawRing) problems.add(sc.name() + ": the watcher never saw the alarm");
      if (!"ended".equals(over.get("state"))) problems.add(sc.name() + ": watch link after the trip answered " + over);
      if (worstWatchGap > 150) problems.add(sc.name() + ": watcher's distance was " + (int) worstWatchGap + " m off");
    } catch (Exception e) {
      problems.add(sc.name() + ": " + e);
      out.append("    FAILED: ").append(e).append('\n');
    }
    report.add(out.toString());
  }

  public static void main(String[] args) throws Exception {
    LiveCheck check = new LiveCheck(args.length > 0 ? args[0] : "http://localhost:8080");
    List<Integer> wanted = new ArrayList<>();
    for (int i = 1; i < args.length; i++) wanted.add(Integer.parseInt(args[i]) - 1);
    if (wanted.isEmpty()) for (int i = 0; i < SCENARIOS.size(); i++) wanted.add(i);
    Reply health = check.call("GET", "/api/health", null);
    System.out.println("Server: " + check.base + " → " + health.json());
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i : wanted) {
        Scenario sc = SCENARIOS.get(i);
        long seed = 1000 + i;
        pool.submit(() -> check.run(sc, seed));
        Thread.sleep(1500); // stagger the starts
      }
      pool.shutdown();
      if (!pool.awaitTermination(30, TimeUnit.MINUTES)) check.problems.add("timed out");
    }
    System.out.println();
    check.report.forEach(System.out::println);
    System.out.println(check.problems.isEmpty() ? "ALL LIVE CHECKS PASSED" : "PROBLEMS:\n  " + String.join("\n  ", check.problems));
    if (!check.problems.isEmpty()) System.exit(1);
  }
}
