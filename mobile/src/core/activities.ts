import { formatPaise } from './money';
import type { ActivityOffer, ChildActivity } from './types';

/** "Chess Club: came to 3 of 5 sessions". */
export function activityLine(a: ChildActivity): string {
  if (a.sessions === 0) return `${a.name}: no sessions yet`;
  return `${a.name}: came to ${a.attended} of ${a.sessions} ${a.sessions === 1 ? 'session' : 'sessions'}`;
}

export const leaderLine = (a: ChildActivity): string | null => (a.leadName ? `Led by ${a.leadName}` : null);

/** What the parent is asked about an activity that needs their consent, and where it stands. */
export function offerLine(o: ActivityOffer): string {
  const cost = o.feePaise === 0 ? 'free' : `fee ${formatPaise(o.feePaise)}`;
  if (o.member) return `${o.name} (${cost}): your child is in.`;
  if (o.decision === 'GIVEN') return `${o.name} (${cost}): you agreed. The school will add your child.`;
  if (o.decision === 'DECLINED') return `${o.name} (${cost}): you said no. You can change your answer.`;
  return `${o.name} (${cost}): the school needs your consent for your child to join.`;
}
