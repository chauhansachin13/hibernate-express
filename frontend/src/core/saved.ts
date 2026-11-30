import type { Place } from '../api';
import { haversine, isValidLatLng } from './geo';

/**
 * Saved places: Home, College, Work and a few favourites, one tap away. Kept on the phone only
 * (nothing is sent anywhere). Home, College and Work hold one place each; favourites hold a few.
 */
export type SaveLabel = 'home' | 'college' | 'work' | 'star';

export interface SavedPlace {
  label: SaveLabel;
  place: Place;
}

export const SAVE_LABELS: readonly { id: SaveLabel; emoji: string; name: string }[] = [
  { id: 'home', emoji: '🏠', name: 'Home' },
  { id: 'college', emoji: '🎓', name: 'College' },
  { id: 'work', emoji: '💼', name: 'Work' },
  { id: 'star', emoji: '⭐', name: 'Favourite' },
];

const MAX_STARS = 6;
/** Two pins this close are the same stop. */
const SAME_PLACE_M = 60;

const labelOf = (id: unknown) => SAVE_LABELS.find((l) => l.id === id);

function isPlace(value: unknown): value is Place {
  const p = value as Place | null;
  return !!p && typeof p.name === 'string' && typeof p.detail === 'string' && isValidLatLng(p);
}

/** Home, College, Work in that order, then favourites (newest first). */
function ordered(list: SavedPlace[]): SavedPlace[] {
  const rank = (s: SavedPlace) => SAVE_LABELS.findIndex((l) => l.id === s.label);
  return list
    .map((s, i) => ({ s, i }))
    .sort((a, b) => rank(a.s) - rank(b.s) || a.i - b.i)
    .map((x) => x.s);
}

/** What was stored, with anything broken or unknown dropped. */
export function sanitizeSaved(raw: unknown): SavedPlace[] {
  if (!Array.isArray(raw)) return [];
  const out: SavedPlace[] = [];
  for (const item of raw as { label?: unknown; place?: unknown }[]) {
    const label = labelOf(item?.label);
    if (!label || !isPlace(item.place)) continue;
    if (label.id !== 'star' && out.some((s) => s.label === label.id)) continue;
    const p = item.place;
    out.push({ label: label.id, place: { name: p.name, detail: p.detail, lat: p.lat, lng: p.lng, kind: p.kind } });
  }
  return ordered(out);
}

export function findSaved(list: readonly SavedPlace[], place: { lat: number; lng: number }): SavedPlace | null {
  return list.find((s) => haversine(s.place, place) <= SAME_PLACE_M) ?? null;
}

/**
 * Saves `place` under `label`. A second Home replaces the first; a place saved before under
 * another label moves to the new one; the oldest favourites make room for new ones.
 */
export function savePlace(list: readonly SavedPlace[], label: SaveLabel, place: Place): SavedPlace[] {
  const kept = list.filter((s) => haversine(s.place, place) > SAME_PLACE_M && (label === 'star' || s.label !== label));
  const entry: SavedPlace = { label, place: { name: place.name, detail: place.detail, lat: place.lat, lng: place.lng, kind: place.kind } };
  const next = ordered([entry, ...kept]);
  const stars = next.filter((s) => s.label === 'star');
  return stars.length > MAX_STARS ? next.filter((s) => s.label !== 'star' || stars.indexOf(s) < MAX_STARS) : next;
}

export function removeSaved(list: readonly SavedPlace[], place: { lat: number; lng: number }): SavedPlace[] {
  return list.filter((s) => haversine(s.place, place) > SAME_PLACE_M);
}

/** "🏠 Home" for Home, College and Work; a favourite goes by the place's own name. */
export function savedTitle(saved: SavedPlace): { emoji: string; text: string } {
  const label = labelOf(saved.label) ?? SAVE_LABELS[3];
  return { emoji: label.emoji, text: saved.label === 'star' ? saved.place.name : label.name };
}
