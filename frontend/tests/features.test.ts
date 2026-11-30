import { describe, expect, it } from 'vitest';
import { serverHas2, type Place, type WatchLive } from '../src/api';
import { announcement, isVoiceLang, spokenDistance, VOICES } from '../src/core/announce';
import { makePuzzle } from '../src/core/puzzle';
import { findSaved, removeSaved, sanitizeSaved, savedTitle, savePlace, type SavedPlace } from '../src/core/saved';
import { addTrip, napRank, NO_STATS, sanitizeStats, sleptDistance, sleptTime } from '../src/core/stats';
import { alarmRuleText, stopLabel, watchRemainLabel, watchStatus } from '../src/core/watch-view';
import { classify, tidyAddress } from '../src/services/google';

// The talking alarm, the wake-up puzzle, saved places and nap stats: everything the phone
// decides by itself for these, without a browser.

describe('the talking alarm', () => {
  it('says distances the way a person would', () => {
    expect(spokenDistance(480, 'en')).toBe('500 metres');
    expect(spokenDistance(20, 'en')).toBe('50 metres'); // never "0 metres"
    expect(spokenDistance(1000, 'en')).toBe('1 kilometre');
    expect(spokenDistance(1630, 'en')).toBe('1.6 kilometres');
    expect(spokenDistance(2000, 'en')).toBe('2 kilometres');
    expect(spokenDistance(12_400, 'en')).toBe('12 kilometres');
    expect(spokenDistance(2000, 'hi')).toBe('2 किलोमीटर');
    expect(spokenDistance(500, 'hi')).toBe('500 मीटर');
    expect(spokenDistance(2000, 'te')).toBe('2 కిలోమీటర్ల');
    expect(spokenDistance(500, 'te')).toBe('500 మీటర్ల');
  });

  it('builds the wake-up sentence in each language', () => {
    expect(announcement('en', 'distance', 'Hanamkonda Bus Station', 2000, 300)).toBe(
      'Wake up! Hanamkonda Bus Station is 2 kilometres away.',
    );
    expect(announcement('hi', 'distance', 'Hanamkonda Bus Station', 2000, 300)).toBe(
      'उठ जाइए! Hanamkonda Bus Station सिर्फ़ 2 किलोमीटर दूर है।',
    );
    expect(announcement('te', 'distance', 'Hanamkonda Bus Station', 2000, 300)).toBe(
      'లేవండి! Hanamkonda Bus Station ఇంకా 2 కిలోమీటర్ల దూరంలో ఉంది.',
    );
  });

  it('speaks minutes for the time alarm and never says zero', () => {
    expect(announcement('en', 'time', 'MGBS', 9000, 600)).toBe('Wake up! About 10 minutes to MGBS.');
    expect(announcement('en', 'time', 'MGBS', 900, 61)).toBe('Wake up! About 1 minute to MGBS.');
    expect(announcement('en', 'time', 'MGBS', 100, 5)).toBe('Wake up! About 1 minute to MGBS.');
    expect(announcement('hi', 'time', 'MGBS', 9000, 600)).toContain('लगभग 10 मिनट');
    expect(announcement('te', 'time', 'MGBS', 9000, 600)).toContain('10 నిమిషాలు ఉన్నాయి');
    expect(announcement('te', 'time', 'MGBS', 900, 60)).toContain('1 నిమిషం ఉంది');
    // No pace yet: the time alarm falls back to distance.
    expect(announcement('en', 'time', 'MGBS', 3000, null)).toBe('Wake up! MGBS is 3 kilometres away.');
  });

  it('has its own words for arrival, snooze and a lost GPS signal', () => {
    expect(announcement('en', 'arrival', 'NIT Warangal', 0, 0)).toBe('You have arrived at NIT Warangal. Time to get off!');
    expect(announcement('hi', 'arrival', 'NIT Warangal', 0, 0)).toContain('पहुँच गए हैं');
    expect(announcement('te', 'arrival', 'NIT Warangal', 0, 0)).toContain('చేరుకున్నారు');
    expect(announcement('en', 'snooze', 'Kazipet', 1500, null)).toBe('Snooze is over. Wake up! Kazipet is 1.5 kilometres away.');
    expect(announcement('en', 'gps-lost', 'Kazipet', 1500, null)).toBe('Wake up! Kazipet may be close.');
  });

  it('copes with a stop that has no name and a distance that is unknown', () => {
    expect(announcement('en', 'distance', '', 2000, null)).toBe('Wake up! Your stop is 2 kilometres away.');
    expect(announcement('hi', 'distance', '  ', 2000, null)).toBe('उठ जाइए! आपका स्टॉप सिर्फ़ 2 किलोमीटर दूर है।');
    expect(announcement('te', 'distance', '', null, null)).toBe('లేవండి! మీ స్టాప్ వస్తోంది.');
    expect(announcement('en', 'distance', 'Kazipet', Number.NaN, null)).toBe('Wake up! Kazipet is coming up.');
  });

  it('knows its languages', () => {
    expect(VOICES.map((v) => v.id)).toEqual(['off', 'en', 'hi', 'te']);
    expect(isVoiceLang('te')).toBe(true);
    expect(isVoiceLang('fr')).toBe(false);
    expect(isVoiceLang(undefined)).toBe(false);
  });
});

describe('the Kumbhakaran test', () => {
  /** A repeatable "random" so every puzzle in a run can be checked. */
  function seeded(seed: number): () => number {
    let s = seed;
    return () => {
      s = (s * 1664525 + 1013904223) % 4294967296;
      return s / 4294967296;
    };
  }

  it('always offers three different answers, exactly one of them right', () => {
    for (let seed = 1; seed <= 500; seed++) {
      const p = makePuzzle(seeded(seed));
      const [a, b] = p.question.split('+').map((n) => Number(n.trim()));
      expect(a + b).toBe(p.answer);
      expect(p.options).toHaveLength(3);
      expect(new Set(p.options).size).toBe(3);
      expect(p.options.filter((o) => o === p.answer)).toHaveLength(1);
      expect(p.options.every((o) => o > 0 && Math.abs(o - p.answer) <= 3)).toBe(true);
    }
  });

  it('puts the right answer in every position over time', () => {
    const positions = new Set<number>();
    for (let seed = 1; seed <= 200; seed++) {
      const p = makePuzzle(seeded(seed));
      positions.add(p.options.indexOf(p.answer));
    }
    expect([...positions].sort()).toEqual([0, 1, 2]);
  });
});

describe('saved places', () => {
  const place = (name: string, lat: number, lng: number): Place => ({ name, detail: 'Telangana', lat, lng, kind: 'poi' });
  const home = place('My house', 17.98, 79.53);
  const college = place('NIT Warangal', 17.9837, 79.5307);

  it('keeps one Home, and a new Home replaces the old one', () => {
    let list: SavedPlace[] = savePlace([], 'home', home);
    list = savePlace(list, 'home', place('New flat', 18.0, 79.6));
    expect(list).toHaveLength(1);
    expect(list[0].place.name).toBe('New flat');
  });

  it('moves a place saved under one label to another instead of listing it twice', () => {
    let list = savePlace([], 'star', college);
    list = savePlace(list, 'college', { ...college, lat: college.lat + 0.0001 }); // same spot, 11 m off
    expect(list).toHaveLength(1);
    expect(list[0].label).toBe('college');
  });

  it('lists Home, College and Work first, then the newest favourites, six at most', () => {
    let list: SavedPlace[] = [];
    for (let i = 0; i < 8; i++) list = savePlace(list, 'star', place(`Stop ${i}`, 17 + i * 0.01, 79));
    list = savePlace(list, 'work', place('Office', 17.5, 78.5));
    list = savePlace(list, 'home', home);
    expect(list.map((s) => s.label)).toEqual(['home', 'work', 'star', 'star', 'star', 'star', 'star', 'star']);
    expect(list.filter((s) => s.label === 'star').map((s) => s.place.name)).toEqual(['Stop 7', 'Stop 6', 'Stop 5', 'Stop 4', 'Stop 3', 'Stop 2']);
  });

  it('finds and removes a saved place by where it is', () => {
    const list = savePlace(savePlace([], 'home', home), 'college', college);
    expect(findSaved(list, { lat: home.lat + 0.0002, lng: home.lng })?.label).toBe('home'); // 22 m away
    expect(findSaved(list, { lat: 18.5, lng: 79.5 })).toBeNull();
    expect(removeSaved(list, home).map((s) => s.label)).toEqual(['college']);
  });

  it('shows the label for Home and the place name for a favourite', () => {
    expect(savedTitle({ label: 'home', place: home })).toEqual({ emoji: '🏠', text: 'Home' });
    expect(savedTitle({ label: 'star', place: college })).toEqual({ emoji: '⭐', text: 'NIT Warangal' });
  });

  it('throws away anything broken in storage', () => {
    const raw = [
      { label: 'home', place: home },
      { label: 'home', place: college }, // a second Home
      { label: 'villa', place: home }, // unknown label
      { label: 'star', place: { name: 'No position', detail: '' } },
      { label: 'star', place: { ...college, lat: 123 } }, // not a latitude
      null,
      'junk',
    ];
    expect(sanitizeSaved(raw)).toEqual([{ label: 'home', place: { name: 'My house', detail: 'Telangana', lat: 17.98, lng: 79.53, kind: 'poi' } }]);
    expect(sanitizeSaved('not a list')).toEqual([]);
    expect(sanitizeSaved(null)).toEqual([]);
  });
});

describe('nap stats', () => {
  it('adds up rides and caps impossible values', () => {
    let stats = addTrip(NO_STATS, 143_000, 3 * 3600, 1);
    stats = addTrip(stats, 8300, 15 * 60, 0);
    expect(stats).toEqual({ trips: 2, metres: 151_300, seconds: 11_700, snoozes: 1 });
    // A clock that jumped a year, a negative distance: counted, but not believed.
    const odd = addTrip(NO_STATS, -5, 365 * 86_400, Number.NaN);
    expect(odd).toEqual({ trips: 1, metres: 0, seconds: 48 * 3600, snoozes: 0 });
  });

  it('reads storage defensively', () => {
    expect(sanitizeStats(null)).toEqual(NO_STATS);
    expect(sanitizeStats({ trips: 3.9, metres: 'far', seconds: -1 })).toEqual({ trips: 3, metres: 0, seconds: 0, snoozes: 0 });
  });

  it('gives a rank that grows with the rides', () => {
    expect(napRank(0)).toMatchObject({ title: 'Wide-awake rookie', next: 1 });
    expect(napRank(1)).toMatchObject({ title: 'Window-seat dozer', next: 4 });
    expect(napRank(6)).toMatchObject({ title: 'Seasoned snoozer', next: 9 });
    expect(napRank(15).title).toBe('Kumbhakaran’s apprentice');
    expect(napRank(400)).toMatchObject({ title: 'Kumbhakaran himself', next: null });
  });

  it('formats what was slept through', () => {
    expect(sleptDistance(850)).toBe('850 m');
    expect(sleptDistance(8300)).toBe('8.3 km');
    expect(sleptDistance(12_000)).toBe('12 km');
    expect(sleptDistance(214_300)).toBe('214 km');
    expect(sleptTime(45 * 60)).toBe('45 min');
    expect(sleptTime(3600)).toBe('1h');
    expect(sleptTime(5 * 3600 + 21 * 60)).toBe('5h 21m');
  });
});

describe("Google's places, tidied for this app", () => {
  it('trusts exact types first', () => {
    expect(classify(['bus_station', 'transit_station', 'point_of_interest'], 'MGBS')).toEqual({ kind: 'bus', category: 'Bus station' });
    expect(classify(['university', 'establishment'], 'NIT Warangal')).toEqual({ kind: 'education', category: 'University' });
    expect(classify(['locality', 'political'], 'Hanamkonda')).toEqual({ kind: 'city', category: 'Locality' });
  });

  it('reads the name when Google is vague', () => {
    expect(classify(['transportation_service', 'point_of_interest', 'establishment'], 'Hanamkonda Bus Station')).toEqual({
      kind: 'bus',
      category: 'Bus station',
    });
    expect(classify(['point_of_interest'], 'Kazipet Railway Station').kind).toBe('train');
    expect(classify([], 'Rajiv Gandhi International Airport').kind).toBe('airport');
    expect(classify(['point_of_interest', 'establishment'], 'Sri Sai Kirana')).toEqual({ kind: 'poi', category: '' });
  });

  it("doesn't call a road a bus station because of its name", () => {
    expect(classify(['route'], 'Bus Stand Road').kind).toBe('street');
    expect(classify(['lodging'], 'Hotel Bus Stand View').kind).toBe('hotel');
  });

  it('drops plus codes from the start of an address', () => {
    expect(tidyAddress('2H38+4GW, Kakaji Nagar Colony, Hanamkonda, Telangana 506001, India')).toBe(
      'Kakaji Nagar Colony, Hanamkonda, Telangana 506001, India',
    );
    expect(tidyAddress('7J9WXGMJ+2R Hyderabad, Telangana')).toBe('Hyderabad, Telangana');
    expect(tidyAddress('Main Road, Kazipet')).toBe('Main Road, Kazipet');
    expect(tidyAddress('')).toBe('');
  });
});

describe('following a shared ride', () => {
  const live = (over: Partial<WatchLive> = {}): WatchLive => ({
    state: 'live',
    stop: { name: 'NIT Warangal', detail: '', lat: 17.98, lng: 79.53, kind: 'education' },
    phase: 'tracking',
    mode: 'road',
    remaining: 6200,
    remainingIsEstimate: false,
    progress: 0.4,
    alarmProgress: 0.8,
    etaSec: 700,
    speedMps: 11,
    gpsLost: false,
    lastFixAgeMs: 900,
    ringing: null,
    snoozed: false,
    approachFired: false,
    along: 4000,
    position: { lat: 17.95, lng: 79.5, accuracy: 9, heading: 40 },
    alarm: { mode: 'road', distanceM: 2000, timeMin: 10 },
    phoneQuietMs: 800,
    routeVersion: 1,
    demo: false,
    timeScale: 1,
    serverTime: 0,
    ...over,
  });

  it('says the rider is probably asleep, and where the alarm is set', () => {
    const s = watchStatus(live());
    expect(s).toMatchObject({ tone: 'ok', pill: 'live', pillText: 'LIVE' });
    expect(s.text).toBe('😴 Probably asleep. The alarm is set for 2.0 km before the stop, or 10 min before.');
    expect(alarmRuleText({ distanceM: 500, timeMin: 0 })).toBe('500 m before the stop');
  });

  it('follows the alarm: ringing, snoozed, answered, arrived', () => {
    expect(watchStatus(live({ ringing: 'distance', approachFired: true }))).toMatchObject({ tone: 'warn', pillText: 'ALARM' });
    expect(watchStatus(live({ snoozed: true, approachFired: true })).text).toContain('snooze');
    expect(watchStatus(live({ approachFired: true })).text).toContain('answered');
    expect(watchStatus(live({ phase: 'arrived', ringing: 'arrival', approachFired: true }))).toMatchObject({
      tone: 'ok',
      pill: 'done',
      text: "🎉 They've reached NIT Warangal.",
    });
  });

  it('admits when it is only estimating', () => {
    // The rider locked the phone: the server hasn't heard from it for a minute.
    expect(watchStatus(live({ phoneQuietMs: 60_000 }))).toMatchObject({ tone: 'warn', pillText: 'ESTIMATE' });
    expect(watchStatus(live({ gpsLost: true }))).toMatchObject({ tone: 'warn', pillText: 'ESTIMATE' });
    // A demo ride has no phone to go quiet.
    expect(watchStatus(live({ demo: true, phoneQuietMs: 60_000 }))).toMatchObject({ tone: 'ok', pill: 'demo', pillText: 'DEMO' });
    // An alarm that is ringing matters more than how the position is known.
    expect(watchStatus(live({ ringing: 'gps-lost', gpsLost: true })).pillText).toBe('ALARM');
  });

  it('waits politely before the trip is under way', () => {
    expect(watchStatus(live({ phase: 'locating', remaining: null })).pillText).toBe('GPS');
    expect(watchStatus(live({ phase: 'routing', remaining: null })).pillText).toBe('ROUTE');
    expect(watchRemainLabel(live({ remaining: null }))).toBe('finding the bus…');
    expect(watchRemainLabel(live())).toBe('by road to go');
    expect(watchRemainLabel(live({ remainingIsEstimate: true }))).toBe('left (estimated)');
    expect(watchRemainLabel(live({ mode: 'rail' }))).toBe('straight-line distance left');
    expect(watchRemainLabel(live({ phase: 'arrived' }))).toBe('they made it');
  });
});

describe('an app that is newer than its server', () => {
  it('knows which servers can share rides and name towns', () => {
    expect(serverHas2('2.0.0')).toBe(true);
    expect(serverHas2('2.1.3')).toBe(true);
    expect(serverHas2('10.0.0')).toBe(true);
    expect(serverHas2('1.0.0')).toBe(false);
    expect(serverHas2('1.9.9')).toBe(false);
    // Not asked yet, or an answer that makes no sense: assume it can, and let a 404 say otherwise.
    expect(serverHas2(null)).toBe(true);
    expect(serverHas2('dev')).toBe(true);
  });
});

describe('a stop with no name, as a watcher reads it', () => {
  it('says "their stop" for a pin dropped on the map', () => {
    expect(stopLabel('Dropped pin')).toBe('their stop');
    expect(stopLabel('Your stop')).toBe('their stop');
    expect(stopLabel('  ')).toBe('their stop');
    expect(stopLabel('Hanamkonda Bus Station')).toBe('Hanamkonda Bus Station');
  });
});

describe('a "transit station" with nothing more exact', () => {
  it('is a railway station when it is called a junction, a bus stop otherwise', () => {
    expect(classify(['transit_station', 'point_of_interest', 'establishment'], 'Kazipet Junction')).toEqual({ kind: 'train', category: 'Railway station' });
    expect(classify(['transit_station', 'point_of_interest'], 'Warangal Jn')).toEqual({ kind: 'train', category: 'Railway station' });
    expect(classify(['transit_station', 'point_of_interest'], 'Subedari')).toEqual({ kind: 'bus', category: 'Transit station' });
    // Exact types and clearer names still win.
    expect(classify(['transit_station', 'bus_station'], 'Hanamkonda Junction').kind).toBe('bus');
    expect(classify(['transit_station'], 'Naim Nagar Bus Stop').kind).toBe('bus');
    // A road crossing called a junction is no transit station: it stays what Google says it is.
    expect(classify(['intersection'], 'Naim Nagar Junction').kind).toBe('street');
  });
});
