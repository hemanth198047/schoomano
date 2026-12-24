import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { ActivityLeaders } from './ActivityLeaders';

describe('ActivityLeaders', () => {
  it('appoints a member of staff and removes a leader', async () => {
    const calls = stubFetch((url, init) => {
      if (init?.method === 'POST') return { body: {} };
      if (url.endsWith('/leaders')) return { body: [{ id: 'l1', personId: 'p1', name: 'Ravi Teacher' }] };
      return {
        body: [
          { personId: 'p1', name: 'Ravi Teacher', status: 'ACTIVE' },
          { personId: 'p2', name: 'Sunita Teacher', status: 'ACTIVE' },
        ],
      };
    });
    renderWithApp(<ActivityLeaders activityId="a1" campusId="c1" canManage />);
    expect(await screen.findByText('Ravi Teacher')).toBeInTheDocument();
    await userEvent.selectOptions(await screen.findByLabelText('Appoint a leader'), 'p2');
    await userEvent.click(screen.getByRole('button', { name: 'Appoint' }));
    const add = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/activities/a1/leaders'))!;
    expect(JSON.parse(String(add.init.body))).toEqual({ personId: 'p2' });
    await userEvent.click(screen.getByRole('button', { name: 'Remove leader Ravi Teacher' }));
    expect(calls.some((c) => c.url.endsWith('/activity-leaders/l1/end'))).toBe(true);
  });
  it('shows leaders without controls to someone who cannot manage', async () => {
    stubFetch(() => ({ body: [{ id: 'l1', personId: 'p1', name: 'Ravi Teacher' }] }));
    renderWithApp(<ActivityLeaders activityId="a1" campusId="c1" canManage={false} />);
    expect(await screen.findByText('Ravi Teacher')).toBeInTheDocument();
    expect(screen.queryByRole('button')).toBeNull();
  });
});
