# Hibernate Express 🐻💤

**Sleep peacefully on the bus — we'll wake you before your stop.**
*“Even Kumbhakaran won’t miss his stop now.”*

![Hibernate Express](frontend/public/og-image.png)

Hibernate Express is a free phone web app for long bus, car and train rides. Pick your stop, choose
when you want to be woken up, and doze off. A **Java server** follows your bus along the **real road
route** and the phone rings a loud alarm (plus vibration and a notification) before you get there —
even through dead zones, and even when there's no signal at the bus stand. No sign-up, no app store.

**Try it on your phone: https://hibernate-express.netlify.app** (the Java server runs on Azure, is
always on, and keeps running trips in PostgreSQL, so a server restart doesn't lose your ride).

## Features

- **One search box, like Google Maps** — place names, addresses, villages and PIN codes, with typos
  forgiven (“hyderbad”); *near me* searches such as “bus stand”, “atm near me”, “hospital near
  Kazipet” (nearest first); coordinates, plus codes (`XGMJ+F7 Warangal`) and Google Maps links,
  including the short `maps.app.goo.gl` links WhatsApp shares. Or just tap the map.
- **Alarm by distance or time** — 500 m to 25 km, or 5 minutes to an hour before arrival, whichever
  comes first. Before you start, a bell on the planned road shows exactly where it will ring. Snooze,
  and a second alarm on arrival in case you dozed off again.
- **The alarm talks** — “Wake up! Hanamkonda Bus Station is 2 kilometres away”, in English, हिन्दी or
  తెలుగు, with the phone's own voice. The alarm turns itself down while it speaks, and says it again
  every few seconds with the distance as it is by then.
- **Share your ride** — one tap makes a link for family: they follow your bus on a map, see how far
  you have left and when you'll arrive, and whether your alarm has rung. The link can only watch, can
  be switched off, and stops working when the trip ends.
- **Saved places** — star a stop as Home, College, Work or a favourite and it is one tap away, on the
  planner and at the top of the search box.
- **Kumbhakaran test** (optional) — a small sum has to be solved before the alarm switches off, for
  people who tap “I'm awake” in their sleep.
- **Where am I?** — the ride screen names the town the bus is passing (“Near Kazipet”).
- **Real road distance** — GPS fixes are map-matched onto the road route (OSRM), safely through
  U-turns and roads used twice; automatic re-routing if the driver takes another road.
- **Safety circle around your stop** — a second, straight-line check on top of the road distance.
  It catches the alarm even if the bus takes a shortcut and the new route never arrives.
- **ETA from your bus's real pace**, including signals and stops, reacting within about two minutes
  when the bus speeds up.
- **Never misses because of signal** — see [Accuracy](#accuracy) below.
- **Made for phones** — full-screen map with a draggable bottom sheet, live countdown, progress bar
  with a moving bus, and lots of small animations (pin drop, route drawing, gliding bus, ringing bell,
  confetti on arrival), all of which switch off with *reduce motion*.
- **Easy on the battery** — night mode keeps the screen awake but almost black, and stops drawing and
  animating everything underneath. A ride nobody touches for a minute switches to it by itself.
- **Five alarm sounds** (including *Kumbhakaran mode*) generated as WAV in code, so they play even
  with the iPhone silent switch on; vibration on Android; notifications.
- **40-second demo ride** on a real road to hear the alarm before a real trip; resumes a trip after an
  accidental reload; recent stops; nap stats (stops reached, distance slept through); installable to
  the home screen.

## Accuracy

Waking you at the right moment is the whole point, so it is tested from three sides.

**1. Simulated rides through the Java engine.** `java -jar hibernate-express.jar accuracy` drives
hundreds of rides with Gaussian GPS noise along a real 143 km OSRM route (Hyderabad MGBS → Hanamkonda)
and synthetic edge cases, through the same `TripEngine` the server runs for real trips. Full report:
[docs/ACCURACY.md](docs/ACCURACY.md). Error = where it rang minus where it should (positive = early):

| Scenario | Rang | 5th–95th percentile | Worst late |
|---|---:|---:|---:|
| Highway 60 km/h, a fix every second, ±10 m GPS | 40/40 | −17 … +17 m | −33 m |
| Highway 80 km/h, a fix every 15 s, ±40 m GPS | 40/40 | −67 … +67 m | −67 m |
| City stop-and-go | 40/40 | −25 … +8 m | −25 m |
| Out-and-back road (same road twice) | 200/200 | −22 … 0 m | −44 m |
| Bus leaves the planned road (re-route) | 30/30 | −28 … 0 m | −28 m |
| GPS dead zone for 5 minutes | 30/30 | +367 … +433 m | never late |
| 10-minute alarm, steady 60 km/h | 30/30 | 0 … +11 s | −1 s |
| 10-minute alarm, bus speeds up near the end | 30/30 | −4 … +12 s | −4 s |

**2. Live trips end to end.** Seven trips at once against the real Java server, on real OSRM roads
in Hanamkonda and Warangal (4.4 km and 13 km), with simulated GPS sent in real time exactly as the
phone sends it. “Rang at” is the bus's true road distance or time left at that moment:

| Live trip | Alarm | Rang at | Result |
|---|---:|---:|---|
| Highway 60 km/h, a fix every second, ±10 m GPS | 2 km | 1,993 m | 0.4 s after the point |
| City 30 km/h with 20 s stops, a fix every 2 s | 1 km | 983 m | within one GPS fix |
| 40 km/h, a fix every 5 s (battery saving) | 500 m | 500 m | on the point |
| 80 km/h, a fix every 10 s (sparse GPS) | 2 km | 1,989 m | 0.5 s after the point |
| 60 km/h, GPS lost for 70 s just before the point | 2 km | 2,017 m | 17 m early |
| 50 km/h | 5 min | 5:03 | 3 s early |
| City 25 km/h with 15 s stops | 5 min | 5:08 | 8 s early |

Every arrival alarm rang 120–195 m before the stop.

The same trips against the **deployed** server on Render's free plan (Singapore), on 22 Nov 2026:

| Live trip on Render | Alarm | Rang at |
|---|---:|---:|
| Highway 60 km/h, a fix every second | 2 km | 1,993 m |
| 40 km/h, a fix every 5 s | 500 m | 522 m |
| 50 km/h | 5 min | 5:00 |

Both arrival alarms rang 133–193 m before the stop.

Version 2.0, on 30 Nov 2026, with each trip also shared and followed on its watch link: once
against a server on the same computer, once against the deployed server on Render (Singapore). The
roads are real (Hanamkonda and Kazipet, 4.5 km and 7.4 km):

| Live trip, also watched on its shared link | Alarm | Rang at, local | Rang at, Render |
|---|---:|---:|---:|
| Highway 60 km/h, a fix every second, ±10 m GPS | 2 km | 1,989 m | 1,987 m |
| 60 km/h, GPS lost for 70 s just before the point | 2 km | 1,990 m | 1,992 m |
| 40 km/h, a fix every 5 s, ±20 m GPS | 500 m | 496 m | 492 m |
| 50 km/h | 5 min | 4:59 | 5:00 |

Arrival alarms rang 148–178 m before the stop (156–164 m on Render). Over 662 checks the watcher's
distance was never more than 3 m from the rider's own figure, the watcher saw every alarm, and every
link answered "ended" after its trip.

Version 2.1, on 8 Dec 2026, against the server on Azure (Hyderabad), restarted with
`az webapp restart` 40 s into the rides. All four trips came back from the database:

| Live trip, server restarted 40 s in | Alarm | Rang at |
|---|---:|---:|
| Highway 60 km/h, a fix every second, ±10 m GPS | 2 km | 1,992 m |
| 60 km/h, GPS lost for 70 s just before the point | 2 km | 1,999 m |
| 40 km/h, a fix every 5 s, ±20 m GPS | 500 m | 487 m |
| 50 km/h | 5 min | 4:59 |

Arrival alarms rang 153–164 m before the stop. Over 321 checks the watcher's distance was never more
than 3 m from the rider's own figure, and every link answered "ended" after its trip.

Run it yourself against any server (it takes about ten minutes, in real time):

```bash
mvn -q -f backend/pom.xml package -DskipTests
java -cp backend/target/classes backend/tools/LiveCheck.java https://your-server
```

**3. When the server can't be reached.** The phone keeps the alarm working on its own
(`frontend/src/trip-client.ts`), and the tests in `frontend/tests/trip-client.test.ts` prove it with a
fake clock, GPS and network:

- after 3 s without an answer the phone checks the alarm rules itself;
- in a dead zone it matches GPS fixes onto the planned road and rings within a second of the right
  point — on a bent road, where a straight-line guess would be 600 m early;
- it applies the same safety circle as the server, so a wrong road match can't make it late;
- with no GPS either, it counts down 15% faster than the bus's measured pace: early, never late;
- with no signal at the start, the trip runs on the phone (straight-line distance, which can never be
  longer than the road, so never late) and moves to the server once it's reachable — without ringing
  the same alarm twice.

These are simulations and tests; real phones add effects (urban canyons, battery saving) that a model
can't fully capture.

**4. Real rides, if the rider agrees.** Settings has a switch, **Share anonymous alarm results**, off
by default. When it is on, the server notes how many metres (or seconds) early or late each alarm
rang on that ride, and nothing else (see [Privacy](#privacy)). The totals are public:

```bash
curl https://hibernate-express-api.azurewebsites.net/api/accuracy
```

- **How "early or late" is measured:** the true road distance left at the moment of the ring is read
  between the GPS fixes just before and just after it. If those fixes are more than 30 s apart, the
  result is thrown away rather than guessed.
- **Time alarms:** they are judged when the bus reaches the stop's arrival circle, from how long the
  ride really took from the ring to there (the last few hundred metres are timed at the bus's speed
  over the minute before).
- **Status:** this went live in version 2.1 (December 2026), so there are no real-ride figures yet.
  The tests check the measurement itself against simulated rides where the truth is known: within
  25 m for distance alarms and 10 s for time alarms.

## How it works

```mermaid
flowchart LR
  subgraph Phone["Phone (TypeScript)"]
    GPS[GPS] --> TC[Trip client]
    TC --> UI[Ride screen · alarm]
    TC -. dead zone .-> SN[Safety net<br/>route matching · dead reckoning]
    SN --> UI
    SB[Search box]
  end
  subgraph Server["Java server (Azure App Service)"]
    API[REST API] --> E[Trip engine]
    E --> FF[Fix filter] --> MM[Map matching] --> PE[Pace estimator] --> AP{Alarm policy<br/>distance OR time}
    FF --> SC[Safety circle<br/>straight line to the stop] --> AP
    API --> S[Search ranking<br/>near-me · plus codes · links]
  end
  TC <-->|fixes / snapshots| API
  SB -->|type-ahead| PH[(Photon)]
  SB -->|Photon results to rank| API
  E --> OSRM[(OSRM routing)]
  S --> NOM[(Nominatim)]
  E -->|sealed trips every 3 s| DB[(PostgreSQL)]
```

- **Map matching** (`trip/RouteTracker.java`): each fix is projected onto the route inside a window
  around the last position, scored by distance, by how far it strays from the progress predicted from
  ground speed, and by travel direction — so U-turns and out-and-back roads never jump to the wrong pass.
- **Pace & ETA** (`trip/PaceEstimator.java`): speed over the remaining distance in an 8-minute window
  and a 2-minute short window. The displayed ETA blends in the router's estimate until enough history
  exists; the time alarm never does — the router assumes a car, so a slow city bus would be woken at
  the start. It waits for about 20 s of measured driving and then takes the faster window (errs early).
- **Alarm policy** (`trip/AlarmPolicy.java`): distance or time, whichever first; snooze; arrival needs
  both the pin to be near *and* little road left.
- **Safety circle** (`trip/TripEngine.java`, `frontend/src/core/route-path.ts`): a second distance
  check that needs no map matching.
  - **How it's drawn:** when a route arrives, the engine finds the alarm point (where X km of road is
    left) and draws a circle around the stop that passes through it. A bus on the route enters the
    circle exactly at the alarm point, and the alarm rings if either check says so.
  - **Off the planned road:** after 10 s off it, the circle grows to the full X km. A straight line
    is never longer than the road, so it can only ring early.
  - **When it switches off:** if the route passes that close to the stop earlier (a loop or a U-turn
    past it), the circle is turned off, because it would ring too soon.
  - **Tested:** a bus takes a shortcut and re-routing never answers. Road distance alone rang 595 m
    late; with the circle it rings on time.
- **Between fixes** (`trip/TripEngine.java`): the remaining distance keeps counting down at the measured
  pace, so sparse GPS (a fix every 5–15 s) doesn't make the alarm late.
- **Search** (`external/PlaceSearch.java`, `frontend/src/api.ts`): the phone fetches Photon's
  type-ahead results over its own connection, and the Java server ranks them together with near-me
  places, plus codes and map links. The public Photon server refuses search requests from cloud hosts
  such as Render, while reverse look-ups and OSRM routing work there. When the server needs another
  place found first ("Ameerpet" in "atm in ameerpet"), it says so and the phone asks once more.
- **Google mode** (`frontend/src/services/google.ts`, `ui/google-map-view.ts`, `ui/smart-map.ts`): with
  a Google Maps key, the app runs on Google's map, and place names are searched with Google Places, so
  even small shops and lanes are found. Links, coordinates and plus codes still go to the Java server.
  Without a key, or if Google refuses it, the app uses OpenStreetMap as before.
- **Screen off** (`push/WebPush.java`, `public/sw.js`): phones pause web pages when locked. The
  server keeps counting down and sends the alarm as a push notification, again every 30 s until it is
  answered. Its "I'm awake" and "Snooze" buttons work from the lock screen.
- **Sharing a ride** (`api/TripStore.java`, `frontend/src/watch.ts`): a trip's id is its only
  credential, so it is never given out. Sharing makes a second random key, the *share token*, that
  only opens `GET /api/watch/{token}`: where the bus is, the distance and time left, and what the
  alarm is doing.
  - **It can only watch:** the token can't be turned back into the trip id, so its holder can't
    answer the alarm, end the trip or send positions.
  - **It doesn't disturb the alarm:** a watcher's requests don't count as the rider's phone being
    heard from, or someone watching would hold back the screen-off alarm.
  - **It ends with the trip:** taking the link back makes it a 404 at once; a trip that ends leaves a
    note for half an hour, so a watcher reads "they arrived" rather than an error.
- **Surviving a restart** (`api/TripPersistence.java`, `store/`): every 3 s, on its own thread, the
  server saves the trips that changed to PostgreSQL. On start it loads them back before it answers
  anyone, so the phone, the share link and the screen-off alarm carry on as if nothing happened.
  - **What is saved:** the stop and alarm settings, which alarms already rang, the pace history as
    "time, metres left" pairs (one per 10 s, no positions), the latest GPS fix only, the push
    subscription and the share link. Not the route and not the GPS trail.
  - **How it comes back:** the engine asks for a fresh route from the last fix, as it does after a
    wrong turn, and the phone downloads it. A train trip goes back on its straight line.
  - **Sealed:** each trip is stored as one AES-256-GCM blob under a SHA-256 hash of its id. The key is
    only in the server's settings, and a blob copied to another row won't open.
  - **Tested** (`RestartTest`, `api/PersistenceTests`): a server stopped mid-ride rings within 15 m of
    the same place as one that never stopped, never rings twice, and still sends a locked phone's
    alarm on time. If the database is unreachable, trips keep running in memory and saving is retried.
  - **Tested live on Azure:** four rides with the server restarted 40 s in all came back from the
    database and rang on time (see [Accuracy](#accuracy)). Azure starts the new server before it
    stops the old one, so the rides saw no outage. For the ~20 s both run, an alarm that falls due
    can reach a locked phone twice, but it is never lost.
- **The talking alarm** (`frontend/src/core/announce.ts`, `services/voice.ts`): the sentence is built
  for the language (Telugu needs "2 కిలోమీటర్ల దూరంలో", not a translated word order) and spoken by the
  browser's speech synthesis. If the phone has no voice for the language, it speaks English rather
  than have an English voice read Telugu letters.
- **Fast to open** (`ui/smart-map.ts`): the OpenStreetMap map (Leaflet) is a separate chunk that is
  only downloaded when Google's map isn't used, and on a first visit the map waits behind the welcome
  screen. The app's own JavaScript is about 42 kB gzipped.

## Project layout

```text
backend/                     Java 21+, Maven; JDK HttpServer + HttpClient, plus the PostgreSQL driver
  src/main/java/com/hibernateexpress/
    api/                     REST API, trip sessions, rate limiting, static files, saving trips
    store/                   PostgreSQL storage and AES-GCM sealing
    trip/                    trip engine, map matching, pace, alarm policy, fix filter, alarm results
    route/                   route geometry and polyline codec
    external/                OSRM routing; place search (Photon, Nominatim, near-me, map links)
    parse/                   coordinates and map links, plus codes
    sim/                     ride simulator and the accuracy simulation
    geo/, json/              geo maths, a tiny JSON reader/writer
  src/test/java/             JUnit 5 tests (181; 11 of them need a PostgreSQL)
frontend/                    phone web app: TypeScript, Vite, Leaflet — no framework
  src/api.ts                 client for the Java API
  src/trip-client.ts         runs a trip against the server, with the offline safety net
  src/app.ts, src/ui/        screens, bottom sheet, map, search box, animations
  src/core/, src/services/   geometry, formatting, sounds; GPS, alarm player, wake lock
  public/sw.js               offline app shell, map tile cache, notification actions
  src/watch.ts               the page behind a shared ride link (/?watch=token)
  tests/                     Vitest (64)
docs/ACCURACY.md             the accuracy report
```

## Run it locally

You need a JDK 21+ with Maven, and Node 20.19+.

```bash
cd backend
mvn package                                        # build + tests → target/hibernate-express.jar
java -jar target/hibernate-express.jar serve       # API on http://localhost:8080
```

Without a database, trips live in memory. To keep them across restarts, point the server at a
PostgreSQL database (it creates its own tables) and give it a data key. `keys` prints a new data key
and a pair of push keys:

```bash
java -jar target/hibernate-express.jar keys
```

```bash
HX_DATABASE_URL=jdbc:postgresql://localhost:5432/hibernate HX_DATABASE_USER=hx HX_DATABASE_PASSWORD=... HX_DATA_KEY=... java -jar target/hibernate-express.jar serve
```

The 11 storage tests run only when `HX_TEST_DATABASE_URL` points at an empty scratch database (they
drop and re-create their tables), for example
`HX_TEST_DATABASE_URL='jdbc:postgresql://localhost:5432/hx_test?user=postgres' mvn verify`. CI runs
them against a PostgreSQL 16 container.

In a second terminal:

```bash
cd frontend
npm install
npm run dev                                        # http://localhost:5180, /api goes to :8080
```

Or run everything from the Java server:

```bash
cd frontend && npm run build
cd ../backend && java -jar target/hibernate-express.jar serve --static ../frontend/dist
```

Other commands: `mvn test` (backend tests), `npm test` and `npm run typecheck` (frontend),
`java -jar target/hibernate-express.jar accuracy ../docs/ACCURACY.md` (re-generate the report),
`npm run icons` (re-render icons and the share image). Location only works on `https://` or
`localhost`.

## API

| Method | Path | What it does |
|---|---|---|
| `GET` | `/api/health` | Status: version, running trips, and whether trips are saved (`database`) |
| `GET` | `/api/search?q=&lat=&lng=&zoom=&explicit=1` | Places, near-me results, coordinates, plus codes, map links |
| `POST` | `/api/search` | The same, ranking Photon results the phone sends (`photon: [{q, result}]`) |
| `GET` | `/api/reverse?lat=&lng=` | Names a point (`&area=1`: the town or village around it) |
| `GET` | `/api/route?from=lat,lng&to=lat,lng` | Road route (encoded polyline) |
| `POST` | `/api/coordinates` | Reads coordinates or a map link from text |
| `POST` | `/api/trips` | Starts a trip (live or demo); `shareResults: true` if the rider agreed to anonymous alarm results |
| `GET` | `/api/trips/{id}` | Trip snapshot: distance, ETA, progress, alarm state |
| `POST` | `/api/trips/{id}/fixes` | Sends a batch of GPS fixes |
| `POST` | `/api/trips/{id}/ack` · `/snooze` | “I'm awake” and snooze |
| `DELETE` | `/api/trips/{id}` | Ends a trip |
| `POST` · `DELETE` | `/api/trips/{id}/share` | Makes a watch-only link for the trip (`{token}`) · takes it back |
| `GET` | `/api/watch/{token}` | What the holder of a shared link sees: position, distance, ETA, alarm state |
| `GET` | `/api/accuracy` | Real-ride alarm results riders agreed to share, per alarm type: count, 10th/50th/90th percentile error, worst late ring |

Trips run in memory (up to 5,000, removed after 3 hours idle). With a database they are also saved
every 3 s and come back after a restart; without one, phones start a new trip automatically and keep
the alarms they already rang. Requests are limited to 60 per 10 s per address. Behind the host's proxy,
that is the address the proxy adds last to `X-Forwarded-For` (without the port Azure puts on it), so a
made-up header or a new connection doesn't reset the count.

## Deploying

The live app runs on Azure (server and database) and Netlify (phone app):

- **Java server on Azure App Service**: https://hibernate-express-api.azurewebsites.net
  - Linux, Java 21, Basic B1 plan with **Always On**, so it never sleeps. Region: India South Central
    (Hyderabad).
  - Health check on `/api/health`; HTTPS only, TLS 1.2 or newer, FTP off.
- **Database: Azure Database for PostgreSQL** (flexible server), in the same region.
  - PostgreSQL 16 on Burstable B1ms with 32 GB; backups kept 7 days.
  - The server connects over TLS and checks the certificate (`sslmode=verify-full`).
  - The firewall lets in only the web app's outbound addresses.
- **Phone app on Netlify**: https://hibernate-express.netlify.app.
  - `frontend/netlify.toml` holds the build settings and the security headers; the content security
    policy names the API's address.

List prices in that region: about US$13 a month for B1, and about US$18 a month for B1ms compute
plus storage (Azure's 12-month free services cover 750 hours of B1ms a month).

**Setting up Azure** (Azure CLI, signed in with `az login`). Keep the secrets out of the shell
history: put `HX_DATABASE_USER`, `HX_DATABASE_PASSWORD` and the output of the `keys` command in a
private file and load it with `set -a; . file; set +a` first.

1. The database:

   ```bash
   az group create --name hibernate-express-rg --location indiasouthcentral
   ```

   ```bash
   az postgres flexible-server create --resource-group hibernate-express-rg --name hibernate-express-db --location indiasouthcentral --tier Burstable --sku-name Standard_B1ms --storage-size 32 --version 16 --admin-user "$HX_DATABASE_USER" --admin-password "$HX_DATABASE_PASSWORD" --public-access None --zonal-resiliency Disabled --backup-retention 7 --geo-redundant-backup Disabled --storage-auto-grow Disabled
   ```

   ```bash
   az postgres flexible-server update --resource-group hibernate-express-rg --name hibernate-express-db --public-access Enabled
   ```

   ```bash
   az postgres flexible-server db create --resource-group hibernate-express-rg --server-name hibernate-express-db --name hibernate
   ```

2. The web app:

   ```bash
   az appservice plan create --resource-group hibernate-express-rg --name hibernate-express-plan --is-linux --sku B1 --location indiasouthcentral
   ```

   ```bash
   az webapp create --resource-group hibernate-express-rg --plan hibernate-express-plan --name hibernate-express-api --runtime "JAVA:21-java21" --https-only true
   ```

   ```bash
   az webapp config set --resource-group hibernate-express-rg --name hibernate-express-api --always-on true --startup-file "java -XX:MaxRAMPercentage=70 -jar /home/site/wwwroot/app.jar serve" --min-tls-version 1.2 --ftps-state Disabled
   ```

   ```bash
   az webapp config set --resource-group hibernate-express-rg --name hibernate-express-api --generic-configurations '{"healthCheckPath": "/api/health"}'
   ```

3. The settings from the table below, from a private JSON file (a list of `{"name": ..., "value": ...}`
   entries) kept outside the repo:

   ```bash
   az webapp config appsettings set --resource-group hibernate-express-rg --name hibernate-express-api --settings @appsettings.json --output none
   ```

   `HX_DATABASE_URL` is
   `jdbc:postgresql://hibernate-express-db.postgres.database.azure.com:5432/hibernate?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory`.

4. One firewall rule per address the web app may connect from. List them:

   ```bash
   az webapp show --resource-group hibernate-express-rg --name hibernate-express-api --query possibleOutboundIpAddresses --output tsv
   ```

   Then, for each address (rules `app-out-1`, `app-out-2`, ...):

   ```bash
   az postgres flexible-server firewall-rule create --resource-group hibernate-express-rg --server-name hibernate-express-db --name app-out-1 --start-ip-address 203.0.113.10 --end-ip-address 203.0.113.10
   ```

5. Build and upload the jar (App Service names it `app.jar`). Run it again after every backend change:

   ```bash
   mvn -q -f backend/pom.xml package
   ```

   ```bash
   az webapp deploy --resource-group hibernate-express-rg --name hibernate-express-api --src-path backend/target/hibernate-express.jar --type jar --track-status false
   ```

   With the startup command set before the first upload, the app can't start until the jar arrives
   ("Unable to access jarfile"), and Azure's start-up tracker can go on reporting that failure after
   the site has started. So the command doesn't wait on the tracker; check the server itself:

   ```bash
   curl https://hibernate-express-api.azurewebsites.net/api/health
   ```

6. Build the phone app against the new server and upload it to Netlify:

   ```bash
   cd frontend && VITE_API_BASE=https://hibernate-express-api.azurewebsites.net npm run build
   ```

   ```bash
   npx netlify-cli deploy --prod --no-build --dir dist
   ```

The server can also run on Render's free plan: `render.yaml` is a Blueprint that builds
`backend/Dockerfile`, and the Docker build runs every test. Free Render instances sleep after 15
minutes without traffic, so set `HX_PUBLIC_URL` there and the server keeps itself awake while trips
are running.

On any other host with Java 21+, run `java -jar hibernate-express.jar serve`. It reads these
environment settings:

| Setting | What it does |
|---|---|
| `PORT` | The port to listen on |
| `HX_ALLOWED_ORIGIN` | The app's origin, for CORS |
| `HX_STATIC` | A folder of built app files, to also serve the app |
| `HX_VAPID_PUBLIC`, `HX_VAPID_PRIVATE` | Fixed push keys, so phone subscriptions survive restarts |
| `HX_DATABASE_URL` | A PostgreSQL JDBC URL: trips are saved there and survive restarts |
| `HX_DATABASE_USER`, `HX_DATABASE_PASSWORD` | The database login |
| `HX_DATA_KEY` | The key that seals saved trips (32 bytes, base64); required with a database |
| `HX_PUBLIC_URL` | The server's own address, called every 10 minutes during trips on hosts that sleep |

`java -jar hibernate-express.jar keys` prints a new `HX_DATA_KEY` and a push key pair. Changing the
data key makes saved trips unreadable (the server then drops them), so keep it with the password.

**Google mode:** create a Maps Platform key with these settings:

- **Services:** Maps JavaScript API and Places API (New).
- **Websites:** restricted to the app's address (and `http://localhost:5180/*` for development).
- **Where it goes:** `frontend/.env.local` (never committed), as `VITE_GOOGLE_MAPS_KEY=...`.

The build bakes the key in. Without a key, the build leaves the Google code out.

## Tips for a perfect nap

- Allow notifications: then the alarm reaches you even if the phone locks. For the loudest alarm keep
  Hibernate Express open (it keeps the screen awake); **Night mode** saves battery. Plug in on long rides.
- Turn the media volume up. On iPhone, *Share → Add to Home Screen* to also get notifications.
- 2 km or 10 minutes is a good default for buses; on a night bus, 15 km or an hour gives time to pack.
- Tap **Share my ride** and send the link home on WhatsApp, so nobody has to call to ask where you are.
- Heavy sleeper? Switch on the **Kumbhakaran test** and the loudest sound.

## Privacy

No account and no analytics. GPS data is personal, so the server keeps as little of it as it can,
for as short a time as it can.

- **GPS:** during a trip, the Hibernate Express server receives your GPS positions to follow you
  along the road. It keeps only the latest one; your trail is never stored.
- **Saved so a restart can't lose your ride:** every few seconds the server saves each running trip
  to its database: your stop and alarm settings, the latest GPS fix, the pace history as "time,
  metres left" pairs (no positions), your browser's push address, and the share link if you made
  one. Each trip is sealed with AES-256-GCM before it is stored, under a one-way hash of its id, so
  the database holds no readable place, position or id; the key is only in the server's settings.
  Demo rides are never saved.
- **Deleted quickly:** a trip is deleted within seconds of ending, or after 3 hours without hearing
  from your phone. A shared link's "they arrived" note goes after about half an hour. Azure keeps
  database backups for 7 days, so a sealed copy can stay in a backup that long; it can't be opened
  without the server's key.
- **Alarm results, only if you agree:** with *Share anonymous alarm results* on in Settings (it is off
  by default), the server stores for each alarm only: the date (no time of day), the app version,
  road or train, which alarm (distance, time or arrival), its setting, how many metres or seconds
  early or late it rang, and how far apart and how accurate the GPS fixes around it were. No place, no
  position, no trip or device id. The totals are public at `/api/accuracy`.
- **Logs:** saving and restoring trips logs counts only, never ids, places or positions.
- **Where:** the server and database are in Azure's India South Central region (Hyderabad).
- **Search:** in Google mode, place names you type go from your phone to Google Places. Otherwise
  they go to Photon (komoot) and to the server; a thorough search ("Search more places") also asks
  Nominatim.
- **Map:** in Google mode the map comes from Google; otherwise its tiles come from OpenStreetMap.
- **Push:** the screen-off alarm goes through your browser's push service (Google, Mozilla or Apple).
- **Routing:** a trip's start and end go to OSRM through the server.
- **Sharing:** only if you tap "Share my ride". Whoever has the link sees that one trip (where the bus
  is, your stop, the time left) until it ends or you switch sharing off.
- **Where the bus is:** to name the town you are passing, the server asks Photon about your position
  rounded to about 100 m, at most once a minute.
- **The voice:** the alarm is spoken by your phone's own text-to-speech; nothing is recorded.
- **Saved places and nap stats** stay on your phone.
- **Map links:** short Google Maps links you paste are expanded by asking Google.

## Credits

Map data and tiles © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors · routing
by [OSRM](https://project-osrm.org/) · search by [Photon](https://photon.komoot.io/) and
[Nominatim](https://nominatim.org/) · maps with [Leaflet](https://leafletjs.com/) · storage in
[PostgreSQL](https://www.postgresql.org/) through [pgJDBC](https://jdbc.postgresql.org/) (BSD-2-Clause) · fonts Manrope and
Barlow Condensed (SIL OFL) · icons in the style of [Lucide](https://lucide.dev/) (ISC).

## License

[MIT](LICENSE) © 2026 Sachin Chauhan
