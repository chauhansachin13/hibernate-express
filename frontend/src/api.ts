import type { LatLng } from './core/geo';

/** Client for the Hibernate Express Java backend. */

export type PlaceKind =
  | 'bus'
  | 'train'
  | 'airport'
  | 'education'
  | 'hospital'
  | 'worship'
  | 'food'
  | 'shop'
  | 'fuel'
  | 'park'
  | 'hotel'
  | 'city'
  | 'street'
  | 'poi'
  | 'pin';
export type TravelMode = 'road' | 'rail';
export type AlarmReason = 'distance' | 'time' | 'gps-lost' | 'arrival' | 'snooze';
export type TripPhase = 'locating' | 'routing' | 'tracking' | 'arrived';

export interface Place {
  name: string;
  detail: string;
  lat: number;
  lng: number;
  kind: PlaceKind;
  /** Short label such as "Bus station" or "Village". */
  category?: string;
}

export interface SearchResult {
  places: Place[];
  /** A thorough search (Enter, or "Search more places") could find more. */
  more: boolean;
  /** Why the list is empty, when there's something useful to say. */
  message?: string;
  /** Type-ahead look-ups the server couldn't make itself: fetch them from Photon and ask again. */
  photonNeeded?: string[];
}

export interface TripSettings {
  mode: TravelMode;
  distanceM: number;
  timeMin: number;
}

export interface RoutePreview {
  kind: 'road' | 'direct';
  provider: string;
  distance: number | null;
  duration: number | null;
  length: number;
  polyline: string;
}

export interface FixJson {
  lat: number;
  lng: number;
  accuracy: number;
  speed: number | null;
  heading: number | null;
}

export interface Snapshot {
  phase: TripPhase;
  mode: TravelMode;
  remaining: number | null;
  remainingIsEstimate: boolean;
  initialRemaining: number | null;
  progress: number;
  alarmProgress: number | null;
  etaSec: number | null;
  speedMps: number | null;
  paceMps: number | null;
  onRoute: boolean;
  rerouting: boolean;
  gpsLost: boolean;
  lastFixAgeMs: number | null;
  ringing: AlarmReason | null;
  snoozeLeftMs: number | null;
  approachFired: boolean;
  along: number | null;
  snapped: LatLng | null;
  fix: FixJson | null;
  routeError: string | null;
  reroutes: number;
  routeVersion: number;
  routeKind: 'road' | 'direct' | null;
  routeProvider: string | null;
  route?: { version: number; polyline: string; length: number; kind: 'road' | 'direct' };
  /** True while the rider is sharing this trip with a watch-only link. */
  shared?: boolean;
  demo: boolean;
  timeScale: number;
  now: number;
  serverTime: number;
}

/** What someone following a shared ride sees (GET /api/watch/{token}): no trip id, nothing to control. */
export interface WatchLive {
  state: 'live';
  stop: Place;
  phase: TripPhase;
  mode: TravelMode;
  remaining: number | null;
  remainingIsEstimate: boolean;
  progress: number;
  alarmProgress: number | null;
  etaSec: number | null;
  speedMps: number | null;
  gpsLost: boolean;
  lastFixAgeMs: number | null;
  ringing: AlarmReason | null;
  snoozed: boolean;
  approachFired: boolean;
  along: number | null;
  /** Where to draw the bus (on the road when the server matched it there). */
  position: { lat: number; lng: number; accuracy: number | null; heading: number | null } | null;
  alarm: TripSettings;
  /** How long since the rider's own phone called the server (a locked phone goes quiet). */
  phoneQuietMs: number;
  routeVersion: number;
  route?: { version: number; polyline: string; length: number; kind: 'road' | 'direct' };
  demo: boolean;
  timeScale: number;
  serverTime: number;
}

/** A shared ride that ended in the last half hour. */
export interface WatchEnded {
  state: 'ended';
  stop: { name: string };
  arrived: boolean;
  endedAt: number;
  serverTime: number;
}

export type WatchState = WatchLive | WatchEnded;

export interface TripCreated {
  tripId: string;
  demo: boolean;
  destination: Place;
  settings: TripSettings;
  snapshot: Snapshot;
}

export interface FixPost {
  sentAt: number;
  fixes: { lat: number; lng: number; accuracy: number; speed: number | null; heading: number | null; timestamp: number }[];
  approachFired?: boolean;
  arrivalFired?: boolean;
}

export class ApiError extends Error {
  readonly status: number;

  constructor(status: number, message: string) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
  }
}

/** Same origin by default (the Java server also serves this app); override with VITE_API_BASE. */
const BASE = ((import.meta.env.VITE_API_BASE as string | undefined) ?? '').replace(/\/$/, '');

/** Where the Java server is, as a full address (the service worker needs it for alarm buttons). */
export const apiOrigin = (): string => BASE || location.origin;

async function request<T>(
  method: string,
  path: string,
  body?: unknown,
  opts: { timeoutMs?: number; signal?: AbortSignal } = {},
): Promise<T> {
  const controller = new AbortController();
  const timer = window.setTimeout(() => controller.abort(), opts.timeoutMs ?? 20_000);
  const forward = () => controller.abort();
  opts.signal?.addEventListener('abort', forward, { once: true });
  try {
    const res = await fetch(`${BASE}/api${path}`, {
      method,
      headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: controller.signal,
    });
    // Any answer below 500 came from the Java server itself, so it is awake.
    if (res.status < 500) serverAwake = true;
    const json = (await res.json().catch(() => ({}))) as { error?: string };
    if (!res.ok) throw new ApiError(res.status, json.error ?? `Request failed (${res.status})`);
    return json as T;
  } catch (err) {
    if (err instanceof ApiError) throw err;
    if (opts.signal?.aborted) throw err;
    throw new ApiError(0, "Can't reach the Hibernate Express server");
  } finally {
    window.clearTimeout(timer);
    opts.signal?.removeEventListener('abort', forward);
  }
}

const p6 = (v: number) => v.toFixed(6);

type Bias = { lat: number; lng: number; zoom: number };
type PhotonLookup = { q: string; result: unknown };

const PHOTON = 'https://photon.komoot.io/api/';

/**
 * Links, coordinates and plus codes are read by the Java server alone; anything else is a place
 * name, so the phone asks Photon for it (the public Photon server refuses some cloud hosts).
 */
export function wantsPhoton(q: string): boolean {
  if (/https?:\/\/|goo\.gl|maps\.app|openstreetmap\.org/i.test(q)) return false;
  if (/^\s*[-+]?\d{1,3}(\.\d+)?°?\s*[NS]?\s*[,\s]\s*[-+]?\d{1,3}(\.\d+)?°?\s*[EW]?\s*$/i.test(q)) return false;
  return !/\b[23456789CFGHJMPQRVWX]{4,8}\+[23456789CFGHJMPQRVWX]{0,3}(?![\w+])/i.test(q);
}

/** Photon type-ahead from the phone itself, asked exactly as the server would ask. Null on failure. */
async function photon(q: string, bias: Bias | null, signal?: AbortSignal): Promise<PhotonLookup | null> {
  const params = new URLSearchParams({ q, limit: '24', lang: 'en' });
  if (bias) {
    params.set('lat', bias.lat.toFixed(4));
    params.set('lon', bias.lng.toFixed(4));
    params.set('zoom', String(Math.min(16, Math.max(4, Math.round(bias.zoom)))));
    params.set('location_bias_scale', '0.4');
  }
  const controller = new AbortController();
  const timer = window.setTimeout(() => controller.abort(), 8000);
  const forward = () => controller.abort();
  signal?.addEventListener('abort', forward, { once: true });
  try {
    const res = await fetch(`${PHOTON}?${params}`, { signal: controller.signal });
    return res.ok ? { q, result: await res.json() } : null;
  } catch {
    return null;
  } finally {
    window.clearTimeout(timer);
    signal?.removeEventListener('abort', forward);
  }
}

let wakeCall: Promise<boolean> | null = null;
/** True once the Java server has answered anything: free hosting naps, and waking takes a while. */
let serverAwake = false;
/** The server's version, once /api/health has told it ("2.0.0"). */
let serverVersion: string | null = null;

/**
 * Whether a server of `version` has the features that arrived in 2.0 (ride sharing, naming the
 * town the bus is in). The app and its server are deployed separately, so a new app can meet an
 * older server for a while; a version not known yet gets the benefit of the doubt.
 */
export function serverHas2(version: string | null): boolean {
  if (version === null) return true;
  const major = Number.parseInt(version, 10);
  return !Number.isFinite(major) || major >= 2;
}

export const api = {
  /** Whether the server has answered since the app opened (false while it may still be waking up). */
  get awake(): boolean {
    return serverAwake;
  },

  /** False when the server is known to be older than 2.0 (no ride sharing, no town names). */
  get has2(): boolean {
    return serverHas2(serverVersion);
  },

  /**
   * Free hosting puts the server to sleep when nobody uses it, and waking it takes up to a minute.
   * The app pings it as it opens, so it is awake by the first search. True once it answers.
   */
  wake(): Promise<boolean> {
    wakeCall ??= (async () => {
      const deadline = Date.now() + 90_000;
      while (navigator.onLine !== false && Date.now() < deadline) {
        try {
          const health = await request<{ version?: string }>('GET', '/health', undefined, { timeoutMs: Math.max(1000, deadline - Date.now()) });
          serverVersion = typeof health.version === 'string' ? health.version : null;
          return true;
        } catch (err) {
          // No answer yet, or the host answering for a server that is still starting: try again.
          if (err instanceof ApiError && err.status > 0 && err.status < 500) return false;
          await new Promise((resolve) => window.setTimeout(resolve, 3000));
        }
      }
      return false;
    })().finally(() => {
      wakeCall = null;
    });
    return wakeCall;
  },

  /**
   * Place search. The phone fetches Photon's type-ahead results itself and the Java server merges
   * and ranks them with near-me places, plus codes and links. If the server needs another place
   * looked up first ("ameerpet" in "atm in ameerpet"), it says so and the phone asks once more.
   */
  async search(
    q: string,
    bias: Bias | null,
    explicit: boolean,
    signal?: AbortSignal,
    onPartial?: (first: SearchResult) => void,
  ): Promise<SearchResult> {
    const opts = { signal, timeoutMs: explicit ? 30_000 : 20_000 };
    const base = {
      q,
      lat: bias ? Number(bias.lat.toFixed(4)) : null,
      lng: bias ? Number(bias.lng.toFixed(4)) : null,
      zoom: bias ? Math.round(bias.zoom) : null,
      explicit,
    };
    const lookups: PhotonLookup[] = [];
    if (wantsPhoton(q)) {
      const own = await photon(q, bias, signal);
      if (own) lookups.push(own);
    }
    const result = await request<SearchResult>('POST', '/search', { ...base, photon: lookups }, opts);
    const needed = (result.photonNeeded ?? []).filter((n) => !lookups.some((l) => l.q.toLowerCase() === n.toLowerCase())).slice(0, 2);
    if (needed.length === 0) return result;
    // Show what there is now; the second round only sharpens it.
    if (result.places.length) onPartial?.(result);
    const more = (await Promise.all(needed.map((n) => photon(n, bias, signal)))).filter((l): l is PhotonLookup => l !== null);
    return more.length ? request<SearchResult>('POST', '/search', { ...base, photon: [...lookups, ...more] }, opts) : result;
  },

  reverse(at: LatLng, signal?: AbortSignal) {
    return request<{ place: Place | null }>('GET', `/reverse?lat=${p6(at.lat)}&lng=${p6(at.lng)}`, undefined, { signal }).then(
      (r) => r.place,
    );
  },

  /** The town or village around a point: where the bus is right now ("Kazipet"). */
  area(at: LatLng) {
    return request<{ place: Place | null }>('GET', `/reverse?lat=${p6(at.lat)}&lng=${p6(at.lng)}&area=1`, undefined, { timeoutMs: 12_000 }).then(
      (r) => r.place,
    );
  },

  route(from: LatLng, to: LatLng, signal?: AbortSignal) {
    const q = `from=${p6(from.lat)},${p6(from.lng)}&to=${p6(to.lat)},${p6(to.lng)}`;
    return request<{ route: RoutePreview }>('GET', `/route?${q}`, undefined, { signal, timeoutMs: 40_000 }).then((r) => r.route);
  },

  coordinates(text: string) {
    return request<{ ok: boolean; lat?: number; lng?: number; error?: string }>('POST', '/coordinates', { text });
  },

  /** The server's key for push subscriptions (screen-off alarms). */
  pushKey() {
    return request<{ publicKey: string }>('GET', '/push/key');
  },

  /** Lets the server send this trip's alarms as push notifications if the page gets paused. */
  subscribePush(tripId: string, subscription: PushSubscriptionJSON) {
    return request<{ ok: boolean }>('POST', `/trips/${encodeURIComponent(tripId)}/push`, { ...subscription, apiBase: apiOrigin() });
  },

  createTrip(body: { destination: Place; settings: TripSettings; demo: boolean; origin?: LatLng | null; shareResults?: boolean }) {
    // Demo rides wait for the road route; live trips answer at once (a short wait, then the phone tracks alone).
    return request<TripCreated>('POST', '/trips', body, { timeoutMs: body.demo ? 45_000 : 15_000 });
  },

  trip(id: string, routeVersion: number) {
    return request<Snapshot>('GET', `/trips/${encodeURIComponent(id)}?routeVersion=${routeVersion}`, undefined, { timeoutMs: 10_000 });
  },

  postFixes(id: string, body: FixPost, routeVersion: number) {
    return request<Snapshot>('POST', `/trips/${encodeURIComponent(id)}/fixes?routeVersion=${routeVersion}`, body, { timeoutMs: 10_000 });
  },

  ack(id: string, routeVersion: number) {
    return request<Snapshot>('POST', `/trips/${encodeURIComponent(id)}/ack?routeVersion=${routeVersion}`);
  },

  snooze(id: string, routeVersion: number) {
    return request<Snapshot>('POST', `/trips/${encodeURIComponent(id)}/snooze?routeVersion=${routeVersion}`);
  },

  /** A watch-only link for this trip (the same one each time until sharing is stopped). */
  shareTrip(id: string) {
    return request<{ token: string }>('POST', `/trips/${encodeURIComponent(id)}/share`);
  },

  unshareTrip(id: string) {
    return request<{ ok: boolean }>('DELETE', `/trips/${encodeURIComponent(id)}/share`);
  },

  /** A shared ride, as whoever holds its link sees it. */
  watch(token: string, routeVersion: number) {
    return request<WatchState>('GET', `/watch/${encodeURIComponent(token)}?routeVersion=${routeVersion}`, undefined, { timeoutMs: 10_000 });
  },

  endTrip(id: string) {
    return request<{ ok: boolean }>('DELETE', `/trips/${encodeURIComponent(id)}`);
  },
};
