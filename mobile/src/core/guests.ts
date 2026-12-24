import type { Client } from './api';

export interface ExpectedGuest {
  id: string;
  visitorName: string;
  organisation: string | null;
  purpose: string;
  expectedOn: string;
}

export const loadMyGuests = (client: Pick<Client, 'request'>, campusId: string) =>
  client.request<ExpectedGuest[]>(`/api/v1/campuses/${campusId}/expected-visitors?view=mine`);

const DAY = /^\d{4}-\d{2}-\d{2}$/;

/** What is missing before a guest can be announced; null when complete. */
export function guestProblem(name: string, purpose: string, day: string): string | null {
  if (name.trim().length < 2) return 'Write the guest’s name (at least 2 letters).';
  if (purpose.trim().length < 2) return 'Say what the visit is for.';
  if (!DAY.test(day)) return 'Write the day as year-month-day, for example 2026-12-28.';
  return null;
}

export const announceGuest = (
  client: Pick<Client, 'request'>,
  campusId: string,
  v: { name: string; organisation: string; purpose: string; day: string },
) =>
  client.request(`/api/v1/campuses/${campusId}/expected-visitors`, {
    method: 'POST',
    json: {
      visitorName: v.name.trim(),
      ...(v.organisation.trim() ? { organisation: v.organisation.trim() } : {}),
      purpose: v.purpose.trim(),
      expectedOn: v.day,
    },
  });

export const cancelGuest = (client: Pick<Client, 'request'>, id: string) =>
  client.request(`/api/v1/expected-visitors/${id}/cancel`, { method: 'POST', json: {} });
