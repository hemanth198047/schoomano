import { describe, expect, it } from 'vitest';
import { activityLine, leaderLine, offerLine } from './activities';
import type { ActivityOffer, ChildActivity } from './types';

const base: ChildActivity = {
  activityId: 'a',
  name: 'Chess Club',
  kind: 'CLUB',
  leadName: null,
  joinedOn: '2026-11-01',
  sessions: 5,
  attended: 3,
};

describe('activities', () => {
  it('says how many sessions the child came to', () => {
    expect(activityLine(base)).toBe('Chess Club: came to 3 of 5 sessions');
    expect(activityLine({ ...base, sessions: 1, attended: 1 })).toBe('Chess Club: came to 1 of 1 session');
  });
  it('says so when nothing has happened yet', () => {
    expect(activityLine({ ...base, sessions: 0, attended: 0 })).toBe('Chess Club: no sessions yet');
  });
  it('names the leader only when there is one', () => {
    expect(leaderLine(base)).toBeNull();
    expect(leaderLine({ ...base, leadName: 'Mr Rao' })).toBe('Led by Mr Rao');
  });

  it('words each stage of a consent request', () => {
    const o: ActivityOffer = {
      activityId: 'a',
      name: 'Robotics',
      kind: 'CLUB',
      feePaise: 50000,
      decision: 'NONE',
      member: false,
    };
    expect(offerLine(o)).toBe(
      'Robotics (fee ₹500.00): the school needs your consent for your child to join.',
    );
    expect(offerLine({ ...o, feePaise: 0, decision: 'GIVEN' })).toBe(
      'Robotics (free): you agreed. The school will add your child.',
    );
    expect(offerLine({ ...o, decision: 'DECLINED' })).toContain('you said no');
    expect(offerLine({ ...o, decision: 'GIVEN', member: true })).toBe(
      'Robotics (fee ₹500.00): your child is in.',
    );
  });
});
