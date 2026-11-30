/**
 * Nap stats: how many rides ended at the right stop, how far and how long you slept through.
 * Counted on the phone only, for the fun of it.
 */
export interface NapStats {
  /** Rides that reached their stop with the app. */
  trips: number;
  metres: number;
  seconds: number;
  snoozes: number;
}

export const NO_STATS: NapStats = { trips: 0, metres: 0, seconds: 0, snoozes: 0 };

const count = (v: unknown): number => (typeof v === 'number' && Number.isFinite(v) && v > 0 ? v : 0);

export function sanitizeStats(raw: unknown): NapStats {
  const s = (raw ?? {}) as Partial<NapStats>;
  return { trips: Math.floor(count(s.trips)), metres: count(s.metres), seconds: count(s.seconds), snoozes: Math.floor(count(s.snoozes)) };
}

/** One more ride that ended at its stop. Absurd values (a clock change mid-ride) are capped. */
export function addTrip(stats: NapStats, metres: number, seconds: number, snoozes: number): NapStats {
  return {
    trips: stats.trips + 1,
    metres: stats.metres + Math.min(count(metres), 3_000_000),
    seconds: stats.seconds + Math.min(count(seconds), 48 * 3600),
    snoozes: stats.snoozes + Math.floor(count(snoozes)),
  };
}

const RANKS: readonly { from: number; title: string; emoji: string }[] = [
  { from: 0, title: 'Wide-awake rookie', emoji: '👀' },
  { from: 1, title: 'Window-seat dozer', emoji: '🪟' },
  { from: 5, title: 'Seasoned snoozer', emoji: '😴' },
  { from: 15, title: 'Kumbhakaran’s apprentice', emoji: '🐻' },
  { from: 40, title: 'Kumbhakaran himself', emoji: '👑' },
];

/** A title that grows with the number of rides. */
export function napRank(trips: number): { title: string; emoji: string; next: number | null } {
  let at = 0;
  for (let i = 0; i < RANKS.length; i++) if (trips >= RANKS[i].from) at = i;
  const next = RANKS[at + 1];
  return { title: RANKS[at].title, emoji: RANKS[at].emoji, next: next ? next.from - trips : null };
}

/** "214 km" / "850 m" slept through. */
export function sleptDistance(metres: number): string {
  if (metres < 1000) return `${Math.round(metres)} m`;
  const km = metres / 1000;
  return `${km < 100 ? km.toFixed(1).replace(/\.0$/, '') : Math.round(km)} km`;
}

/** "3h 20m" / "45 min" slept through (short, to fit a small tile). */
export function sleptTime(seconds: number): string {
  const min = Math.round(seconds / 60);
  if (min < 60) return `${min} min`;
  const h = Math.floor(min / 60);
  const m = min % 60;
  return m === 0 ? `${h}h` : `${h}h ${m}m`;
}
