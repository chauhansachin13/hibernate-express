import type { AlarmReason } from '../api';

/**
 * What the alarm says out loud: "Wake up! Hanamkonda Bus Station is 2 kilometres away." A beep
 * says wake up; a voice also says how far, without unlocking the phone or finding your glasses.
 */

export type VoiceLang = 'off' | 'en' | 'hi' | 'te';
export type SpokenLang = Exclude<VoiceLang, 'off'>;

export const VOICES: readonly { id: VoiceLang; label: string; bcp47: string }[] = [
  { id: 'off', label: 'Off', bcp47: '' },
  { id: 'en', label: 'English', bcp47: 'en-IN' },
  { id: 'hi', label: 'हिन्दी', bcp47: 'hi-IN' },
  { id: 'te', label: 'తెలుగు', bcp47: 'te-IN' },
];

export const isVoiceLang = (value: unknown): value is VoiceLang => VOICES.some((v) => v.id === value);

/** What to call the stop when it has no name yet (the Test button before a stop is picked). */
export const YOUR_STOP: Record<SpokenLang, string> = { en: 'your stop', hi: 'आपका स्टॉप', te: 'మీ స్టాప్' };

/** A distance as a person would say it: 480 m -> "500", 1630 m -> "1.6", 12 400 m -> "12". */
function rounded(metres: number): { value: string; km: boolean; one: boolean } {
  if (metres < 975) {
    const m = Math.max(50, Math.round(metres / 50) * 50);
    return { value: String(m), km: false, one: false };
  }
  const km = metres < 9950 ? Math.round(metres / 100) / 10 : Math.round(metres / 1000);
  return { value: String(km), km: true, one: km === 1 };
}

export function spokenDistance(metres: number, lang: SpokenLang): string {
  const d = rounded(metres);
  switch (lang) {
    case 'en':
      return `${d.value} ${d.km ? (d.one ? 'kilometre' : 'kilometres') : 'metres'}`;
    case 'hi':
      return `${d.value} ${d.km ? 'किलोमीटर' : 'मीटर'}`;
    case 'te':
      // The form used before "దూరంలో" (… away).
      return `${d.value} ${d.km ? 'కిలోమీటర్ల' : 'మీటర్ల'}`;
  }
}

const minutes = (etaSec: number) => Math.max(1, Math.round(etaSec / 60));

/**
 * The sentence for an alarm. `metres` and `etaSec` are what is left right now (null when unknown);
 * the time alarm speaks minutes, the others speak distance.
 */
export function announcement(
  lang: SpokenLang,
  reason: AlarmReason,
  name: string,
  metres: number | null,
  etaSec: number | null,
): string {
  const stop = name.trim() || YOUR_STOP[lang];
  const far = metres !== null && Number.isFinite(metres) ? spokenDistance(metres, lang) : null;
  const min = etaSec !== null && Number.isFinite(etaSec) ? minutes(etaSec) : null;
  switch (lang) {
    case 'en': {
      if (reason === 'arrival') return `You have arrived at ${stop}. Time to get off!`;
      if (reason === 'gps-lost') return `Wake up! ${stop.charAt(0).toUpperCase() + stop.slice(1)} may be close.`;
      if (reason === 'time' && min !== null) return `Wake up! About ${min} ${min === 1 ? 'minute' : 'minutes'} to ${stop}.`;
      // "Your stop is…" starts a sentence; a real name already has its capital.
      const first = stop.charAt(0).toUpperCase() + stop.slice(1);
      const body = far ? `${first} is ${far} away.` : `${first} is coming up.`;
      return reason === 'snooze' ? `Snooze is over. Wake up! ${body}` : `Wake up! ${body}`;
    }
    case 'hi': {
      if (reason === 'arrival') return `आप ${stop} पहुँच गए हैं। उतरने का समय हो गया!`;
      if (reason === 'gps-lost') return `उठ जाइए! ${stop} पास ही हो सकता है।`;
      if (reason === 'time' && min !== null) return `उठ जाइए! ${stop} पहुँचने में लगभग ${min} मिनट बाकी हैं।`;
      const body = far ? `${stop} सिर्फ़ ${far} दूर है।` : `${stop} आने वाला है।`;
      return reason === 'snooze' ? `स्नूज़ ख़त्म। उठ जाइए! ${body}` : `उठ जाइए! ${body}`;
    }
    case 'te': {
      if (reason === 'arrival') return `మీరు ${stop} చేరుకున్నారు. దిగే సమయం అయింది!`;
      if (reason === 'gps-lost') return `లేవండి! ${stop} దగ్గరలోనే ఉండవచ్చు.`;
      if (reason === 'time' && min !== null) {
        return min === 1
          ? `లేవండి! ${stop} చేరడానికి ఇంకా సుమారు 1 నిమిషం ఉంది.`
          : `లేవండి! ${stop} చేరడానికి ఇంకా సుమారు ${min} నిమిషాలు ఉన్నాయి.`;
      }
      const body = far ? `${stop} ఇంకా ${far} దూరంలో ఉంది.` : `${stop} వస్తోంది.`;
      return reason === 'snooze' ? `స్నూజ్ అయిపోయింది. లేవండి! ${body}` : `లేవండి! ${body}`;
    }
  }
}
