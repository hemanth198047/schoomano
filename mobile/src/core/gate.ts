import type { Client } from './api';
import type { Me } from './types';

/** Roles that run the front gate: they record visitors coming and going. */
export const GATE_ROLES = ['front_desk', 'campus_admin', 'group_admin'];

export const isGateStaff = (me: { roles: { roleKey: string }[] }): boolean =>
  me.roles.some((r) => GATE_ROLES.includes(r.roleKey));

/** Someone at the gate desk and nothing else (no class, no child, no approvals) lands on the gate screen. */
export const isGateOnly = (me: { roles: { roleKey: string }[] }): boolean =>
  me.roles.some((r) => r.roleKey === 'front_desk');

export interface Inside {
  id: string;
  visitorName: string;
  organisation: string | null;
  purpose: string;
  host: string | null;
  badgeNo: string | null;
  checkedInAt: string;
}

/** A guest the gate expects today: either announced for today, or on a standing pass whose day it is. */
export interface Due {
  /** The path that checks this guest in. */
  arrivePath: string;
  visitorName: string;
  purpose: string;
  host: string;
  standing: boolean;
}

export interface GateView {
  inside: Inside[];
  due: Due[];
}

/** The campuses this person runs a gate for: those named in their grants, every campus for a school-wide grant. */
export async function gateCampuses(
  client: Pick<Client, 'request'>,
  me: Me,
): Promise<{ id: string; name: string }[]> {
  const mine = me.roles.filter((r) => GATE_ROLES.includes(r.roleKey));
  const found = new Map<string, string>();
  for (const r of mine) if (r.scopeLevel === 'CAMPUS') found.set(r.scopeId, r.scopeName);
  if (mine.some((r) => r.scopeLevel === 'GROUP' || r.scopeLevel === 'LEGAL_ENTITY')) {
    const all = await client.request<{ id: string; name: string }[]>('/api/v1/campuses');
    for (const c of all) found.set(c.id, c.name);
  }
  return [...found].map(([id, name]) => ({ id, name }));
}

export async function loadGate(client: Pick<Client, 'request'>, campusId: string): Promise<GateView> {
  const base = `/api/v1/campuses/${campusId}`;
  const [inside, expected, standing] = await Promise.all([
    client.request<Inside[]>(`${base}/visits?view=inside`),
    client
      .request<{ id: string; visitorName: string; purpose: string; host: string }[]>(
        `${base}/expected-visitors?view=today`,
      )
      .catch(() => []),
    client
      .request<{ id: string; visitorName: string; purpose: string; host: string }[]>(
        `${base}/standing-passes?view=today`,
      )
      .catch(() => []),
  ]);
  const due: Due[] = [
    ...expected.map((e) => ({
      arrivePath: `/api/v1/expected-visitors/${e.id}/arrive`,
      visitorName: e.visitorName,
      purpose: e.purpose,
      host: e.host,
      standing: false,
    })),
    ...standing.map((p) => ({
      arrivePath: `/api/v1/standing-passes/${p.id}/arrive`,
      visitorName: p.visitorName,
      purpose: p.purpose,
      host: p.host,
      standing: true,
    })),
  ];
  return { inside, due };
}

export const checkIn = (client: Pick<Client, 'request'>, due: Due, badgeNo: string) =>
  client.request(due.arrivePath, { method: 'POST', json: badgeNo.trim() ? { badgeNo: badgeNo.trim() } : {} });

export const checkOut = (client: Pick<Client, 'request'>, id: string) =>
  client.request(`/api/v1/visits/${id}/checkout`, { method: 'POST', json: {} });

/** "Dev Patel to see Ravi Teacher (Demo)", with the badge when there is one. */
export function insideLine(v: Inside): string {
  const to = v.host ? ` to see ${v.host}` : '';
  return `${v.visitorName}${to} (${v.purpose})${v.badgeNo ? `, badge ${v.badgeNo}` : ''}`;
}

export const dueLine = (d: Due): string =>
  `${d.visitorName} to see ${d.host} (${d.purpose})${d.standing ? ', regular guest' : ''}`;
