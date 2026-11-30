import { VOICES, type SpokenLang, type VoiceLang } from '../core/announce';

/** Turns the alarm sound down while the voice speaks, and back up after. */
export type Duck = (on: boolean) => void;

const norm = (lang: string) => lang.toLowerCase().replace('_', '-');

/**
 * Says the alarm out loud with the phone's own text-to-speech: no audio files to download, and
 * it works offline once the phone has the voice. Browsers only let a page speak after the user
 * has touched it, so `unlock()` runs inside the tap on "Start trip", like the alarm sound.
 */
export class Announcer {
  readonly supported = 'speechSynthesis' in window && 'SpeechSynthesisUtterance' in window;
  private repeatTimer = 0;
  private running = false;
  /** Counts sentences, so an old one ending late can tell it is no longer the current one. */
  private turn = 0;

  constructor() {
    // Phones load their list of voices lazily: asking early has it ready by the time it's needed.
    if (this.supported) {
      try {
        window.speechSynthesis.getVoices();
      } catch {
        // No voices: `usable` will say so.
      }
    }
  }

  private voices(lang: SpokenLang): SpeechSynthesisVoice[] {
    try {
      return window.speechSynthesis.getVoices().filter((v) => norm(v.lang).startsWith(lang));
    } catch {
      return [];
    }
  }

  /**
   * The language the alarm will really speak: the chosen one if this phone has a voice for it,
   * otherwise English (a Telugu sentence read by an English voice is just noise). Null = silent.
   */
  usable(lang: VoiceLang): SpokenLang | null {
    if (!this.supported || lang === 'off') return null;
    if (lang === 'en') return 'en';
    let listed = 0;
    try {
      listed = window.speechSynthesis.getVoices().length;
    } catch {
      listed = 0;
    }
    // An empty list means "not loaded yet" on many phones, not "no voices": try the language.
    return listed === 0 || this.voices(lang).length > 0 ? lang : 'en';
  }

  /** Call inside a tap, before the first real announcement. */
  unlock(): void {
    if (!this.supported) return;
    try {
      const silent = new SpeechSynthesisUtterance(' ');
      silent.volume = 0;
      window.speechSynthesis.speak(silent);
    } catch {
      // Speech isn't allowed here: the alarm sound still rings.
    }
  }

  /** Says `text` once; resolves when it has finished (straight away if this phone can't speak). */
  say(text: string, lang: SpokenLang, duck?: Duck): Promise<void> {
    return new Promise((resolve) => {
      if (!this.supported || !text) {
        resolve();
        return;
      }
      // A sentence cut short by the next one must not turn the alarm back up under it.
      const turn = ++this.turn;
      let done = false;
      let safety = 0;
      const finish = () => {
        if (done) return;
        done = true;
        window.clearTimeout(safety);
        if (turn === this.turn) duck?.(false);
        resolve();
      };
      try {
        const synth = window.speechSynthesis;
        if (synth.speaking || synth.pending) synth.cancel();
        const utterance = new SpeechSynthesisUtterance(text);
        const bcp47 = VOICES.find((v) => v.id === lang)?.bcp47 ?? 'en-IN';
        utterance.lang = bcp47;
        // A voice for exactly this region first (en-IN), then one stored on the phone.
        const voices = this.voices(lang);
        const voice = voices.find((v) => norm(v.lang) === norm(bcp47)) ?? voices.find((v) => v.localService) ?? voices[0];
        if (voice) utterance.voice = voice;
        utterance.rate = 0.95;
        utterance.volume = 1;
        utterance.onend = finish;
        utterance.onerror = finish;
        duck?.(true);
        synth.speak(utterance);
        // Some phones never report the end: the alarm must not stay turned down.
        safety = window.setTimeout(finish, 9000);
      } catch {
        finish();
      }
    });
  }

  /** Says what `text()` returns after `firstMs`, then again every `everyMs`, until `stop()`. */
  repeat(text: () => string | null, lang: SpokenLang, duck?: Duck, firstMs = 1400, everyMs = 11_000): void {
    this.stop();
    this.running = true;
    const tick = async () => {
      if (!this.running) return;
      const line = text();
      if (line) await this.say(line, lang, duck);
      if (this.running) this.repeatTimer = window.setTimeout(() => void tick(), everyMs);
    };
    this.repeatTimer = window.setTimeout(() => void tick(), firstMs);
  }

  stop(): void {
    this.running = false;
    window.clearTimeout(this.repeatTimer);
    if (!this.supported) return;
    try {
      window.speechSynthesis.cancel();
    } catch {
      // Nothing was being said.
    }
  }
}
