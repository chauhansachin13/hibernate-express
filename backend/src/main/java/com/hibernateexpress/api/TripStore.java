package com.hibernateexpress.api;

import com.hibernateexpress.trip.TripPhase;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

/**
 * In-memory trips keyed by unguessable ids (the id is the only credential a trip has). Idle
 * trips are purged, and the total is capped so the server can't be filled up.
 *
 * <p>A rider can also hand out a <em>share token</em>: a second unguessable key that only lets
 * its holder watch the trip. It can't be turned back into the trip id, so someone following
 * along can never answer the alarm, end the trip or send positions.
 *
 * <p>"How it ended" notes are kept under a hash of the share token ({@link #key}), the same key
 * the database uses, so notes saved before a restart still answer the old link.
 */
public final class TripStore {

  /** How a shared trip ended, kept a little while so a watcher sees "they arrived", not an error. */
  public record Ended(String stop, boolean arrived, long at) {}

  static final long ENDED_TTL_MS = 30 * 60_000L;
  private static final int MAX_ENDED = 5000;

  private final ConcurrentHashMap<String, TripSession> sessions = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, String> shares = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, Ended> ended = new ConcurrentHashMap<>();
  private final SecureRandom random = new SecureRandom();
  private final LongSupplier wall;
  private final int maxSessions;
  private final long idleTtlMs;

  public TripStore(LongSupplier wall, int maxSessions, long idleTtlMs) {
    this.wall = wall;
    this.maxSessions = maxSessions;
    this.idleTtlMs = idleTtlMs;
  }

  /** SHA-256 of a trip id or share token, in hex: what the database stores instead of the token. */
  static String key(String token) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  long idleTtlMs() {
    return idleTtlMs;
  }

  private String token() {
    byte[] bytes = new byte[18];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  public String add(TripSession session) {
    if (sessions.size() >= maxSessions) purge();
    if (sessions.size() >= maxSessions) throw new ApiError(503, "The server is busy, please try again in a minute");
    String id = token();
    sessions.put(id, session);
    return id;
  }

  public TripSession get(String id) {
    TripSession session = id == null ? null : sessions.get(id);
    if (session == null) throw ApiError.notFound("Trip not found. It may have ended or expired.");
    session.touch(wall.getAsLong());
    return session;
  }

  public void remove(String id) {
    TripSession session = sessions.remove(id);
    if (session != null) retire(session);
  }

  public int size() {
    return sessions.size();
  }

  /** Every trip, without counting as the rider looking at it (for the server's own checks). */
  public void forEach(BiConsumer<String, TripSession> action) {
    sessions.forEach(action);
  }

  /** Whether any real (not demo) trip is in progress. */
  public boolean anyLive() {
    return sessions.values().stream().anyMatch(s -> !s.isDemo());
  }

  /** Drops trips nobody has looked at for a while, and old "how it ended" notes. */
  public void purge() {
    long now = wall.getAsLong();
    long cutoff = now - idleTtlMs;
    sessions.entrySet().removeIf(e -> {
      boolean stale = e.getValue().lastSeen() < cutoff;
      if (stale) retire(e.getValue());
      return stale;
    });
    ended.values().removeIf(note -> now - note.at() > ENDED_TTL_MS);
  }

  // ------------------------------------------------------------------- sharing a ride

  /** The rider's share token for trip {@code id}: made on the first call, the same one after. */
  public String share(String id) {
    TripSession session = get(id);
    synchronized (session) {
      String token = session.shareToken();
      if (token == null) {
        token = token();
        session.setShareToken(token);
        shares.put(token, id);
      }
      return token;
    }
  }

  /** Stops sharing: the old link stops working at once, and a new share gets a new link. */
  public void unshare(String id) {
    TripSession session = get(id);
    synchronized (session) {
      String token = session.shareToken();
      if (token != null) shares.remove(token);
      session.setShareToken(null);
    }
  }

  /**
   * The trip a share token points at, or null. Unlike {@link #get}, this does not count as the
   * rider's phone being heard from: someone watching must not stop the screen-off alarm.
   */
  public TripSession watch(String token) {
    String id = token == null ? null : shares.get(token);
    return id == null ? null : sessions.get(id);
  }

  /** How the trip behind a share token ended, if it ended in the last half hour. */
  public Ended ended(String token) {
    Ended note = token == null ? null : ended.get(key(token));
    return note != null && wall.getAsLong() - note.at() <= ENDED_TTL_MS ? note : null;
  }

  // ------------------------------------------------------- after a server restart

  /** Puts back a trip saved before a restart, under its old id and share link. */
  void restore(String id, TripSession session) {
    sessions.put(id, session);
    String token = session.shareToken();
    if (token != null) shares.put(token, id);
  }

  /** Puts back a "how it ended" note saved before a restart, under its {@link #key}. */
  void restoreEnded(String key, Ended note) {
    ended.put(key, note);
  }

  /** Every "how it ended" note by its {@link #key}, for saving. */
  void forEachEnded(BiConsumer<String, Ended> action) {
    ended.forEach(action);
  }

  /** A trip is over: free its engine, and leave a note for anyone who was watching it. */
  private void retire(TripSession session) {
    String token;
    synchronized (session) {
      token = session.shareToken();
      session.setShareToken(null);
    }
    if (token != null) {
      shares.remove(token);
      long now = wall.getAsLong();
      boolean arrived = false;
      try {
        arrived = session.refresh(now).phase() == TripPhase.ARRIVED;
      } catch (RuntimeException e) {
        // The note still says the trip ended; only "arrived" stays unknown.
      }
      if (ended.size() >= MAX_ENDED) ended.clear();
      ended.put(key(token), new Ended(session.destination().name(), arrived, now));
    }
    session.engine().dispose();
  }
}
