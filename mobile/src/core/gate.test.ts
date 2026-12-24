/* eslint-disable @typescript-eslint/no-explicit-any */
import { describe, expect, it, vi } from 'vitest';
import {
  checkIn,
  checkOut,
  dueLine,
  gateCampuses,
  insideLine,
  isGateOnly,
  isGateStaff,
  loadGate,
} from './gate';
import type { Me } from './types';

const me = (roles: Me['roles']): Me => ({
  personId: 'p',
  displayName: 'Gate',
  tenant: { id: 't', slug: 's', name: 'S' },
  roles,
  children: [],
});

describe('gate', () => {
  it('knows who runs a gate', () => {
    expect(isGateStaff({ roles: [{ roleKey: 'front_desk' }] })).toBe(true);
    expect(isGateStaff({ roles: [{ roleKey: 'teacher' }] })).toBe(false);
    expect(isGateOnly({ roles: [{ roleKey: 'campus_admin' }] })).toBe(false);
    expect(isGateOnly({ roles: [{ roleKey: 'front_desk' }] })).toBe(true);
  });

  it('takes campuses from the grants, or every campus for a school-wide grant', async () => {
    const request = vi.fn().mockResolvedValue([
      { id: 'c1', name: 'North' },
      { id: 'c2', name: 'South' },
    ]);
    const one = me([{ roleKey: 'front_desk', scopeLevel: 'CAMPUS', scopeId: 'c2', scopeName: 'South' }]);
    expect(await gateCampuses({ request }, one)).toEqual([{ id: 'c2', name: 'South' }]);
    expect(request).not.toHaveBeenCalled();
    const all = me([{ roleKey: 'group_admin', scopeLevel: 'GROUP', scopeId: 't', scopeName: 'S' }]);
    expect((await gateCampuses({ request }, all)).length).toBe(2);
  });

  it('lists who is inside and who is due, announced guests and regular guests together', async () => {
    const request = vi.fn(async (path: string): Promise<any> => {
      if (path.includes('/visits'))
        return [
          {
            id: 'v1',
            visitorName: 'Dev Patel',
            organisation: null,
            purpose: 'Demo',
            host: 'Ravi',
            badgeNo: '7',
            checkedInAt: 'x',
          },
        ];
      if (path.includes('/expected-visitors'))
        return [{ id: 'e1', visitorName: 'Guest A', purpose: 'Talk', host: 'Asha' }];
      return [{ id: 'p1', visitorName: 'Vendor Rao', purpose: 'Delivery', host: 'Asha' }];
    });
    const g = await loadGate({ request }, 'c1');
    expect(g.inside.map(insideLine)).toEqual(['Dev Patel to see Ravi (Demo), badge 7']);
    expect(g.due.map((d) => d.arrivePath)).toEqual([
      '/api/v1/expected-visitors/e1/arrive',
      '/api/v1/standing-passes/p1/arrive',
    ]);
    expect(dueLine(g.due[1]!)).toBe('Vendor Rao to see Asha (Delivery), regular guest');
  });

  it('still shows the gate when a list the role cannot see refuses', async () => {
    const request = vi.fn(async (path: string): Promise<any> => {
      if (path.includes('/visits')) return [];
      throw new Error('404');
    });
    expect(await loadGate({ request }, 'c1')).toEqual({ inside: [], due: [] });
  });

  it('checks guests in with an optional badge and out again', async () => {
    const request = vi.fn().mockResolvedValue({});
    const due = {
      arrivePath: '/api/v1/standing-passes/p1/arrive',
      visitorName: 'V',
      purpose: 'x',
      host: 'h',
      standing: true,
    };
    await checkIn({ request }, due, ' 12 ');
    expect(request).toHaveBeenCalledWith('/api/v1/standing-passes/p1/arrive', {
      method: 'POST',
      json: { badgeNo: '12' },
    });
    await checkIn({ request }, due, '');
    expect(request).toHaveBeenLastCalledWith('/api/v1/standing-passes/p1/arrive', {
      method: 'POST',
      json: {},
    });
    await checkOut({ request }, 'v1');
    expect(request).toHaveBeenLastCalledWith('/api/v1/visits/v1/checkout', { method: 'POST', json: {} });
  });
});
