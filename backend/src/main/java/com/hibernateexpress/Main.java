package com.hibernateexpress;

import com.hibernateexpress.api.ApiServer;
import com.hibernateexpress.api.Services;
import com.hibernateexpress.external.GeocodingClient;
import com.hibernateexpress.external.HttpFetcher;
import com.hibernateexpress.external.JdkHttpFetcher;
import com.hibernateexpress.external.LinkResolver;
import com.hibernateexpress.external.OsrmClient;
import com.hibernateexpress.push.PushSender;
import com.hibernateexpress.push.WebPush;
import com.hibernateexpress.sim.AccuracyReport;
import com.hibernateexpress.store.Database;
import com.hibernateexpress.store.PostgresDatabase;
import com.hibernateexpress.store.Sealer;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.LongSupplier;

/**
 * Entry point.
 *
 * <pre>
 *   java -jar hibernate-express.jar serve [--port 8080] [--static ../frontend/dist]
 *   java -jar hibernate-express.jar accuracy [../docs/ACCURACY.md]
 *   java -jar hibernate-express.jar keys
 * </pre>
 *
 * Environment: PORT, HX_STATIC (frontend build to serve), HX_ALLOWED_ORIGIN (CORS, default *),
 * HX_VAPID_PUBLIC and HX_VAPID_PRIVATE (screen-off alarm keys), and to keep trips across restarts
 * HX_DATABASE_URL (jdbc:postgresql://...), HX_DATABASE_USER, HX_DATABASE_PASSWORD and HX_DATA_KEY
 * (the key trips are sealed with before they are stored).
 */
public final class Main {

  private static final String USAGE =
      """
      Hibernate Express backend
        serve [--port 8080] [--static ../frontend/dist]   run the API (and serve the frontend)
        accuracy [../docs/ACCURACY.md]                     run the accuracy simulation
        keys                                               print fresh HX_DATA_KEY and VAPID keys for a new host
      """;

  private Main() {}

  public static void main(String[] args) throws Exception {
    String command = args.length > 0 ? args[0] : "serve";
    switch (command) {
      case "serve" -> serve(args);
      case "accuracy" -> AccuracyReport.write(Path.of(args.length > 1 ? args[1] : "../docs/ACCURACY.md"));
      case "keys" -> keys();
      default -> {
        System.err.print(USAGE);
        System.exit(2);
      }
    }
  }

  private static void serve(String[] args) throws Exception {
    int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
    String staticDir = System.getenv("HX_STATIC");
    for (int i = 1; i < args.length - 1; i++) {
      if (args[i].equals("--port")) port = Integer.parseInt(args[i + 1]);
      if (args[i].equals("--static")) staticDir = args[i + 1];
    }
    Path staticRoot = null;
    if (staticDir != null && Files.isDirectory(Path.of(staticDir))) staticRoot = Path.of(staticDir);
    else if (staticDir == null && Files.isDirectory(Path.of("../frontend/dist"))) staticRoot = Path.of("../frontend/dist");

    LongSupplier clock = System::currentTimeMillis;
    HttpFetcher http = new JdkHttpFetcher("HibernateExpress/1.0 (bus stop alarm)");
    GeocodingClient photon = new GeocodingClient(http, clock);
    Services services =
        new Services(
            new OsrmClient(http, clock),
            photon,
            photon,
            new LinkResolver.Jdk("HibernateExpress/1.0 (bus stop alarm)", clock),
            clock);
    // Screen-off alarms: fixed keys from the environment keep phone subscriptions valid across
    // restarts (without them, phones simply subscribe again to the new key).
    String vapidPublic = System.getenv("HX_VAPID_PUBLIC");
    String vapidPrivate = System.getenv("HX_VAPID_PRIVATE");
    WebPush push = vapidPublic != null && vapidPrivate != null
        ? WebPush.fromKeys(vapidPublic, vapidPrivate, ApiServer.PUSH_SUBJECT)
        : WebPush.generate(ApiServer.PUSH_SUBJECT);
    String publicUrl = System.getenv().getOrDefault("HX_PUBLIC_URL", System.getenv("RENDER_EXTERNAL_URL"));
    // Trips kept in PostgreSQL survive restarts; without a database they live in memory only.
    Database database = null;
    Sealer sealer = null;
    String databaseUrl = System.getenv("HX_DATABASE_URL");
    if (databaseUrl != null && !databaseUrl.isBlank()) {
      String dataKey = System.getenv("HX_DATA_KEY");
      if (dataKey == null || dataKey.isBlank()) {
        throw new IllegalStateException("HX_DATABASE_URL is set but HX_DATA_KEY is not: trips are sealed with it before they are stored");
      }
      sealer = Sealer.fromBase64(dataKey);
      database = new PostgresDatabase(databaseUrl, System.getenv("HX_DATABASE_USER"), System.getenv("HX_DATABASE_PASSWORD"));
    }
    ApiServer server = new ApiServer(
        new InetSocketAddress(port),
        services,
        staticRoot,
        System.getenv("HX_ALLOWED_ORIGIN"),
        push,
        PushSender.jdk(),
        publicUrl,
        database,
        sealer);
    server.start();
    Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "hx-shutdown"));
    System.out.println(
        "Hibernate Express backend on http://localhost:" + server.port()
            + (staticRoot != null ? " (serving " + staticRoot.toAbsolutePath().normalize() + ")" : " (API only)")
            + (database != null ? ", trips kept in PostgreSQL" : ", trips in memory only"));
  }

  /** Fresh secrets for a new host, as environment lines. Keep them private: they unlock trips and alarms. */
  private static void keys() {
    WebPush push = WebPush.generate(ApiServer.PUSH_SUBJECT);
    System.out.println("HX_DATA_KEY=" + Sealer.newKey());
    System.out.println("HX_VAPID_PUBLIC=" + push.publicKey());
    System.out.println("HX_VAPID_PRIVATE=" + push.privateKey());
  }
}
