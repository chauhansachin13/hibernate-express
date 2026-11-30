import { api, ApiError, type WatchEnded, type WatchLive } from './api';
import { formatAgo, formatClock, formatDuration, splitDistance } from './core/format';
import { clamp } from './core/geo';
import { decodePolyline } from './core/polyline';
import { RoutePath } from './core/route-path';
import { stopLabel, watchRemainLabel, watchStatus } from './core/watch-view';
import { KEYS, loadJSON, saveJSON } from './services/device';
import { tweenNumber } from './ui/fx';
import type { MapStyle } from './ui/map-view';
import { SmartMap } from './ui/smart-map';

function el<T extends HTMLElement = HTMLElement>(id: string): T {
  const node = document.getElementById(id);
  if (!node) throw new Error(`Missing #${id}`);
  return node as T;
}

/** How often to ask the server where the bus is. */
const POLL_MS = 4000;
const POLL_DEMO_MS = 1500;
const POLL_HIDDEN_MS = 20_000;

/**
 * Following someone else's ride: the page behind a shared link (`/?watch=<token>`). It shows the
 * bus on the map, the distance and time left, and what the rider's alarm is doing. The link can
 * only watch: this page never has the trip's id, so nothing here can touch the rider's trip.
 */
export class WatchApp {
  private readonly token: string;
  private readonly app = el('app');
  private readonly card = el('watch');
  private readonly map: SmartMap;
  private route: RoutePath | null = null;
  private routeVersion = -1;
  private last: WatchLive | null = null;
  /** When the last answer arrived (this phone's clock). */
  private lastAt = 0;
  private failures = 0;
  private timer = 0;
  private over = false;
  private fitted = false;
  private stopKey = '';

  constructor(token: string) {
    this.token = token;
    const style: MapStyle = loadJSON<MapStyle>(KEYS.mapStyle, 'dark') === 'light' ? 'light' : 'dark';
    this.map = new SmartMap(
      el('map'),
      style,
      () => this.card.offsetHeight,
      () => 126,
    );
  }

  start(): void {
    this.app.classList.add('is-watching');
    this.card.hidden = false;
    document.title = 'Following a ride · Hibernate Express';
    // The map's round buttons sit just above the card, whatever height it has.
    const fabs = el('mapFabs');
    const place = () => fabs.style.setProperty('--sheet-visible', `${this.card.offsetHeight}px`);
    new ResizeObserver(place).observe(this.card);
    place();

    el('styleBtn').addEventListener('click', () => {
      const next: MapStyle = this.map.style === 'dark' ? 'light' : 'dark';
      this.map.setStyle(next);
      saveJSON(KEYS.mapStyle, next);
    });
    el('followBtn').addEventListener('click', () => {
      this.map.setFollowing(true);
      const s = this.last;
      if (s?.position) this.map.fit([s.position, s.stop]);
    });
    this.map.onFollowChange = (following) => {
      el('followBtn').hidden = following || this.over;
    };
    // The bear takes a watcher to the app itself; the share button passes this same link on.
    el('aboutBtn').addEventListener('click', () => {
      location.href = '/';
    });
    el('shareBtn').addEventListener('click', () => void this.passOn());

    window.setInterval(() => this.renderAge(), 1000);
    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'visible') void this.poll();
    });
    void this.poll();
  }

  private async passOn(): Promise<void> {
    const url = location.href;
    try {
      if (navigator.share) await navigator.share({ title: 'Follow this ride', url });
      else await navigator.clipboard.writeText(url);
    } catch {
      // Cancelled, or no clipboard: the address bar still has the link.
    }
  }

  private async poll(): Promise<void> {
    window.clearTimeout(this.timer);
    if (this.over) return;
    let next = POLL_MS;
    try {
      const state = await api.watch(this.token, this.routeVersion);
      this.failures = 0;
      if (state.state === 'ended') {
        this.showEnded(state);
        return;
      }
      this.show(state);
      if (state.demo) next = POLL_DEMO_MS;
    } catch (err) {
      if (err instanceof ApiError && err.status === 404) {
        this.showGone();
        return;
      }
      this.failures++;
      if (err instanceof ApiError && err.status === 429) next = POLL_MS * 2;
      this.renderAge();
    }
    this.timer = window.setTimeout(() => void this.poll(), document.hidden ? POLL_HIDDEN_MS : next);
  }

  private show(s: WatchLive): void {
    this.last = s;
    this.lastAt = Date.now();
    if (s.route) {
      this.route = new RoutePath(decodePolyline(s.route.polyline));
      this.routeVersion = s.route.version;
    }

    el('watchEyebrow').textContent = s.demo ? 'Demo ride · live' : 'Live ride';
    el('watchTitle').textContent = `On the way to ${stopLabel(s.stop.name)}`;

    const value = el('watchRemain');
    const unit = el('watchUnit');
    if (s.remaining === null) {
      delete value.dataset.value;
      value.textContent = '—';
      unit.textContent = '';
    } else {
      tweenNumber(
        value,
        s.remaining,
        (v) => {
          const d = splitDistance(v);
          unit.textContent = d.unit;
          return `${s.remainingIsEstimate ? '~' : ''}${d.value}`;
        },
        s.demo ? 480 : 900,
      );
    }
    el('watchRemainLabel').textContent = watchRemainLabel(s);

    let eta = '—';
    let etaLabel = 'estimated arrival';
    if (s.phase === 'arrived') {
      eta = 'Here!';
      etaLabel = 'they have arrived';
    } else if (s.etaSec !== null) {
      eta = formatDuration(s.etaSec);
      etaLabel = s.demo ? 'left · simulated time' : `arrives ≈ ${formatClock(Date.now() + s.etaSec * 1000)}`;
    } else if (s.phase === 'tracking' && s.remaining !== null) {
      eta = 'Stopped';
      etaLabel = 'waiting to move';
    }
    el('watchEta').textContent = eta;
    el('watchEtaLabel').textContent = etaLabel;

    const pct = Math.round((s.phase === 'arrived' ? 1 : clamp(s.progress, 0, 1)) * 1000) / 10;
    el('watchFill').style.width = `${pct}%`;
    const bus = el('watchBus');
    bus.style.left = `${pct}%`;
    bus.classList.toggle('is-moving', (s.speedMps ?? 0) > 1 && s.phase !== 'arrived');
    el('watchTrack').setAttribute('aria-valuenow', String(Math.round(pct)));
    const bell = el('watchBell');
    const ap = s.alarmProgress;
    const showBell = ap !== null && ap > 0.02 && ap < 0.99;
    bell.hidden = !showBell;
    if (showBell) {
      bell.style.left = `${ap * 100}%`;
      bell.classList.toggle('rang', s.approachFired);
    }

    const status = watchStatus(s);
    const line = el('watchStatus');
    if (line.textContent !== status.text) line.textContent = status.text;
    line.dataset.tone = status.tone;
    el('watchPill').dataset.state = status.pill;
    el('watchPillText').textContent = status.pillText;

    const maps = el<HTMLAnchorElement>('watchMaps');
    maps.hidden = !s.position;
    if (s.position) maps.href = `https://www.google.com/maps/search/?api=1&query=${s.position.lat.toFixed(6)},${s.position.lng.toFixed(6)}`;

    document.title =
      s.phase === 'arrived'
        ? `Arrived at ${stopLabel(s.stop.name)} · Hibernate Express`
        : s.etaSec !== null
          ? `${formatDuration(s.etaSec)} to ${stopLabel(s.stop.name)} · Hibernate Express`
          : `Following a ride to ${stopLabel(s.stop.name)} · Hibernate Express`;

    this.renderAge();
    this.renderMap(s);
  }

  private renderMap(s: WatchLive): void {
    // Once: setting the stop again would drop its pin from the sky on every update.
    const stopKey = `${s.stop.lat},${s.stop.lng}`;
    if (stopKey !== this.stopKey) {
      this.stopKey = stopKey;
      this.map.setDestination(s.stop);
      if (!s.position) this.map.focus(s.stop, 13);
    }
    if (this.route) {
      const length = this.route.length;
      this.map.setTripRoute(this.route, s.along ?? 0, length > s.alarm.distanceM ? length - s.alarm.distanceM : null);
    }
    this.map.setAlarmNear(!s.approachFired && s.remaining !== null && s.remaining <= s.alarm.distanceM * 1.6);
    const at = s.position;
    if (!at) return;
    // The bus glides between updates instead of jumping.
    this.map.setUser({ lat: at.lat, lng: at.lng, accuracy: at.accuracy ?? 20, heading: at.heading, speed: s.speedMps }, s.demo ? 1400 : 3800);
    if (this.fitted) {
      this.map.track(at, s.stop);
    } else {
      this.fitted = true;
      this.map.setFollowing(true);
      this.map.fit([at, s.stop]);
    }
  }

  /** "Updated 4 s ago", or that the connection is being retried. */
  private renderAge(): void {
    if (this.over) return;
    const line = el('watchUpdated');
    const age = this.lastAt ? formatAgo(Date.now() - this.lastAt) : null;
    const text =
      this.failures > 0
        ? age
          ? `Reconnecting… last update ${age}`
          : 'Connecting… (the server may be waking up, up to a minute)'
        : age
          ? `Updated ${age}`
          : 'Connecting…';
    if (line.textContent !== text) line.textContent = text;
    line.dataset.tone = this.failures > 1 ? 'warn' : '';
  }

  private finish(title: string, text: string, pillText: string): void {
    this.over = true;
    window.clearTimeout(this.timer);
    el('watchEyebrow').textContent = 'Shared ride';
    el('watchTitle').textContent = title;
    el('watchNumbers').hidden = true;
    el('watchTrack').hidden = true;
    el('watchMaps').hidden = true;
    el('followBtn').hidden = true;
    // The bus and its road leave the map with the ride (a link that was taken back shows nothing).
    this.map.setUser(null);
    this.map.setTripRoute(null, 0, null);
    this.map.setAlarmNear(false);
    const line = el('watchStatus');
    line.textContent = text;
    line.dataset.tone = 'info';
    el('watchPill').dataset.state = 'done';
    el('watchPillText').textContent = pillText;
    el('watchUpdated').textContent = '';
    document.title = `${title} · Hibernate Express`;
  }

  private showEnded(s: WatchEnded): void {
    const at = formatClock(s.endedAt);
    this.finish(
      s.arrived ? `Arrived at ${stopLabel(s.stop.name)}` : 'This ride has ended',
      s.arrived ? `🎉 They reached ${stopLabel(s.stop.name)} at ${at} and switched the alarm off.` : `The ride to ${stopLabel(s.stop.name)} was ended at ${at}.`,
      s.arrived ? 'ARRIVED' : 'ENDED',
    );
  }

  private showGone(): void {
    this.map.setDestination(null);
    this.finish("This ride isn't shared any more", 'The link has expired, or sharing was switched off. Ask for a new link to follow the next ride.', 'ENDED');
  }
}
