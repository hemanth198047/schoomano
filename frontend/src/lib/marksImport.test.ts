import { describe, expect, it } from 'vitest';
import { readMarks } from './marksImport';

const refs = new Set(['S1', 'S2', 'S3']);

describe('readMarks', () => {
  it('reads numbers, absent and exempt, and skips a heading', () => {
    const r = readMarks('ref,marks\nS1,18.5\nS2\tA\nS3;exempt', 20, refs);
    expect(r.problems).toEqual([]);
    expect(r.marks).toEqual({
      S1: { kind: 'SCORED', marks: '18.5' },
      S2: { kind: 'ABSENT' },
      S3: { kind: 'EXEMPT' },
    });
  });
  it('says which lines cannot be used and keeps the rest', () => {
    const r = readMarks('S1,25\nS9,10\nS2,x\nS3,5\nS3,6', 20, refs);
    expect(r.marks).toEqual({ S3: { kind: 'SCORED', marks: '5' } });
    expect(r.problems).toEqual([
      'Line 1: 25 is not between 0 and 20.',
      'Line 2: S9 is not in this class.',
      'Line 3: "x" is not a number, A (absent) or E (exempt).',
      'Line 5: S3 appears twice.',
    ]);
  });
});
