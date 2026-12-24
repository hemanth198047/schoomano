import type { Client } from './api';

export interface DueItem {
  id: string;
  title: string;
  category: string;
  ownerName: string;
  nextDueOn: string | null;
  standing: 'OVERDUE' | 'DUE_SOON' | 'CURRENT' | 'DONE' | 'RETIRED';
  campusId: string;
  campusName: string;
}

/** Items that are overdue or due soon across the given campuses, overdue first and then by date. A campus that refuses is skipped. */
export async function loadDue(
  client: Pick<Client, 'request'>,
  campuses: { id: string; name: string }[],
): Promise<DueItem[]> {
  const lists = await Promise.all(
    campuses.map((c) =>
      client
        .request<Omit<DueItem, 'campusId' | 'campusName'>[]>(`/api/v1/campuses/${c.id}/compliance-items`)
        .then((rows) => rows.map((r) => ({ ...r, campusId: c.id, campusName: c.name })))
        .catch(() => [] as DueItem[]),
    ),
  );
  return lists
    .flat()
    .filter((i) => i.standing === 'OVERDUE' || i.standing === 'DUE_SOON')
    .sort((a, b) => {
      if (a.standing !== b.standing) return a.standing === 'OVERDUE' ? -1 : 1;
      return (a.nextDueOn ?? '').localeCompare(b.nextDueOn ?? '');
    });
}

export function dueLine(i: DueItem): string {
  const when = i.nextDueOn ?? 'no date';
  return i.standing === 'OVERDUE' ? `Overdue since ${when}` : `Due ${when}`;
}

/** What is missing before evidence can be sent; null when it is complete. The date is today (India) unless chosen. */
export function evidenceProblem(reference: string): string | null {
  const r = reference.trim();
  if (r.length > 0 && r.length < 2) return 'The reference needs at least 2 characters.';
  if (r.length > 200) return 'The reference is too long (200 characters at most).';
  return null;
}

export const recordDone = (client: Pick<Client, 'request'>, id: string, doneOn: string, reference: string) =>
  client.request(`/api/v1/compliance-items/${id}/evidence`, {
    method: 'POST',
    json: reference.trim() ? { doneOn, reference: reference.trim() } : { doneOn },
  });

/** Today's date in India as YYYY-MM-DD, whatever the phone's own zone. */
export function todayIst(now: Date = new Date()): string {
  return new Date(now.getTime() + 5.5 * 3600 * 1000).toISOString().slice(0, 10);
}
