package com.hibernateexpress.api;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hibernateexpress.route.RouteLine;
import com.hibernateexpress.store.Database;
import com.hibernateexpress.store.MemoryDatabase;
import org.junit.jupiter.api.Test;

class MemoryPersistenceTest extends PersistenceTests {

  final MemoryDatabase db = new MemoryDatabase();

  @Override
  Database open() {
    return db;
  }

  @Test
  void anUnreachableDatabaseNeverStopsTheAlarm() throws Exception {
    db.down = true;
    ApiServer a = start(sealer); // nothing to restore: it starts anyway
    String id = createTrip(a, 4, true);
    RouteLine road = road(4);
    boolean rang = false;
    for (double along = 0; along <= road.length() && !rang; along += 100) {
      rang = fix(a, id, road.pointAt(along), 10).get("ringing") != null;
    }
    assertTrue(rang, "the alarm rang with the database down");
    assertDoesNotThrow(a::saveNow);
    assertTrue(db.trips.isEmpty());
    db.down = false;
    a.saveNow();
    assertEquals(1, db.trips.size(), "saved once the database was back");
    assertEquals(1, db.results.size(), "with the result measured while it was down");
  }
}
