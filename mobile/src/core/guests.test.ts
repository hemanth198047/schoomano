/* eslint-disable @typescript-eslint/no-explicit-any */
import { describe, expect, it, vi } from 'vitest';
import { announceGuest, cancelGuest, guestProblem, loadMyGuests } from './guests';

describe('announcing a guest from the phone', () => {
  it('checks what is missing', () => {
    expect(guestProblem('A', 'Meeting', '2026-12-28')).toMatch(/name/);
    expect(guestProblem('Anil', '', '2026-12-28')).toMatch(/visit is for/);
    expect(guestProblem('Anil', 'Meeting', '28/12')).toMatch(/year-month-day/);
    expect(guestProblem(' Anil ', 'Meeting', '2026-12-28')).toBeNull();
  });

  it('lists, announces and cancels', async () => {
    const request = vi.fn(async (): Promise<any> => []);
    await loadMyGuests({ request } as never, 'c1');
    expect(request).toHaveBeenCalledWith('/api/v1/campuses/c1/expected-visitors?view=mine');
    await announceGuest({ request } as never, 'c1', {
      name: ' Anil ',
      organisation: ' ',
      purpose: ' Meeting ',
      day: '2026-12-28',
    });
    expect(request).toHaveBeenLastCalledWith('/api/v1/campuses/c1/expected-visitors', {
      method: 'POST',
      json: { visitorName: 'Anil', purpose: 'Meeting', expectedOn: '2026-12-28' },
    });
    await cancelGuest({ request } as never, 'g1');
    expect(request).toHaveBeenLastCalledWith('/api/v1/expected-visitors/g1/cancel', {
      method: 'POST',
      json: {},
    });
  });
});
