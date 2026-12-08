package com.hibernateexpress.trip;

/** Why the alarm is ringing. */
public enum AlarmReason {
  DISTANCE("distance"),
  TIME("time"),
  GPS_LOST("gps-lost"),
  ARRIVAL("arrival"),
  SNOOZE("snooze");

  private final String json;

  AlarmReason(String json) {
    this.json = json;
  }

  public String json() {
    return json;
  }

  /** The reason with this JSON name, or null for none (or one this version doesn't know). */
  public static AlarmReason fromJson(String value) {
    for (AlarmReason r : values()) {
      if (r.json.equals(value)) return r;
    }
    return null;
  }

  @Override
  public String toString() {
    return json;
  }
}
