/**
 * The wake-up puzzle: a sum you can only get right with your eyes open. Small numbers on purpose:
 * it has to prove you're awake, not that you're good at arithmetic.
 */
export interface Puzzle {
  question: string;
  /** Three choices in random order, one of them right. */
  options: number[];
  answer: number;
}

export function makePuzzle(random: () => number = Math.random): Puzzle {
  const pick = (min: number, max: number) => min + Math.floor(random() * (max - min + 1));
  const a = pick(3, 9);
  const b = pick(3, 9);
  const answer = a + b;
  // Two wrong answers close enough that a guess won't do, never equal to the right one.
  const wrong = new Set<number>();
  while (wrong.size < 2) {
    const off = pick(1, 3) * (random() < 0.5 ? -1 : 1);
    const candidate = answer + off;
    if (candidate !== answer && candidate > 0) wrong.add(candidate);
  }
  const options = [answer, ...wrong];
  // Fisher-Yates shuffle.
  for (let i = options.length - 1; i > 0; i--) {
    const j = Math.floor(random() * (i + 1));
    [options[i], options[j]] = [options[j], options[i]];
  }
  return { question: `${a} + ${b}`, options, answer };
}
