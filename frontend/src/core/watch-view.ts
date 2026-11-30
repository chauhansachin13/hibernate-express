import type { WatchLive } from '../api';
import { formatDistance } from './format';

/**
 * Words for someone following a shared ride: what the rider's alarm is doing right now, in one
 * line, and the label for the little status pill.
 */
export interface WatchStatus {
  tone: 'ok' | 'warn' | 'info';
  text: string;
  /** The pill's look (same names as the rider's own pill) and its text. */
  pill: 'live' | 'demo' | 'warn' | 'locating' | 'done';
  pillText: string;
}

/** A phone that hasn't called the server for this long has its screen off or no signal. */
const QUIET_MS = 20_000;

/** The stop as a watcher should read it: a pin dropped on the map has no name worth showing. */
export function stopLabel(name: string): string {
  const n = name.trim();
  return n === '' || /^(dropped pin|your stop)$/i.test(n) ? 'their stop' : n;
}

/** "2.0 km before the stop, or 10 min before" */
export function alarmRuleText(alarm: { distanceM: number; timeMin: number }): string {
  return `${formatDistance(alarm.distanceM)} before the stop${alarm.timeMin > 0 ? `, or ${alarm.timeMin} min before` : ''}`;
}

export function watchStatus(s: WatchLive): WatchStatus {
  const live = s.demo ? 'demo' : 'live';
  const liveText = s.demo ? 'DEMO' : 'LIVE';
  if (s.phase === 'arrived') return { tone: 'ok', text: `🎉 They've reached ${stopLabel(s.stop.name)}.`, pill: 'done', pillText: 'ARRIVED' };
  if (s.phase === 'locating') return { tone: 'info', text: "Waiting for their phone's GPS…", pill: 'locating', pillText: 'GPS' };
  if (s.phase === 'routing') return { tone: 'info', text: 'Finding the road to their stop…', pill: 'locating', pillText: 'ROUTE' };
  if (s.ringing) return { tone: 'warn', text: '⏰ Their alarm is ringing right now. Wakey wakey!', pill: 'warn', pillText: 'ALARM' };
  if (s.snoozed) return { tone: 'info', text: '💤 They hit snooze. It rings again in a couple of minutes.', pill: live, pillText: liveText };
  if (s.gpsLost || (!s.demo && s.phoneQuietMs > QUIET_MS)) {
    return {
      tone: 'warn',
      text: "🔒 Their phone has gone quiet (screen off or no signal), so this is worked out from the bus's pace. The alarm still reaches them.",
      pill: 'warn',
      pillText: 'ESTIMATE',
    };
  }
  if (s.approachFired) return { tone: 'ok', text: '☀️ Their alarm rang and they answered it. Nearly there.', pill: live, pillText: liveText };
  return { tone: 'ok', text: `😴 Probably asleep. The alarm is set for ${alarmRuleText(s.alarm)}.`, pill: live, pillText: liveText };
}

/** "by road to go" and friends, for the line under the big distance. */
export function watchRemainLabel(s: WatchLive): string {
  if (s.phase === 'arrived') return 'they made it';
  if (s.remaining === null) return 'finding the bus…';
  if (s.mode === 'rail') return 'straight-line distance left';
  return s.remainingIsEstimate ? 'left (estimated)' : 'by road to go';
}
