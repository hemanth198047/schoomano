import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { HouseView } from '../api/types';
import { renderWithApp, stubFetch } from '../test/render';
import { HouseLeaders } from './HouseLeaders';

const houses: HouseView[] = [{ id: 'h1', name: 'Ruby', colour: null, status: 'ACTIVE', members: 4 }];

describe('HouseLeaders', () => {
  it('lists captains and lets the office appoint and end a post', async () => {
    const calls = stubFetch((url, init) => {
      if (url.includes('/house-leaders'))
        return {
          body: [
            {
              houseId: 'h1',
              house: 'Ruby',
              role: 'CAPTAIN',
              studentId: 's9',
              student: 'Isha Rao',
              appointedOn: '2026-12-01',
            },
          ],
        };
      if (url.includes('/students?'))
        return { body: { students: [{ id: 's1', displayName: 'Anaya', schoolRef: 'A1' }] } };
      return init.method ? { body: [] } : { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    renderWithApp(<HouseLeaders campusId="c" yearId="y" canManage houses={houses} />);
    expect(await screen.findByText(/Ruby: Captain Isha Rao/)).toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText('Post'), 'VICE_CAPTAIN');
    await user.type(screen.getByLabelText('Find a child for the post'), 'Anaya');
    await user.click(screen.getByRole('button', { name: 'Search for the child' }));
    await user.click(await screen.findByRole('button', { name: 'Appoint Anaya' }));
    const put = calls.find((c) => c.init.method === 'PUT');
    expect(put?.url).toMatch(/\/houses\/h1\/leaders$/);
    expect(JSON.parse(String(put?.init.body))).toEqual({ role: 'VICE_CAPTAIN', studentId: 's1' });
    await user.click(screen.getByRole('button', { name: 'End Captain of Ruby' }));
    expect(calls.some((c) => c.url.endsWith('/houses/h1/leaders/CAPTAIN/end'))).toBe(true);
  });

  it('shows the captains to people who cannot change them', async () => {
    stubFetch(() => ({ body: [] }));
    renderWithApp(<HouseLeaders campusId="c" yearId="y" canManage={false} houses={houses} />);
    expect(await screen.findByText('No captains appointed yet.')).toBeInTheDocument();
    expect(screen.queryByLabelText('Post')).not.toBeInTheDocument();
  });
});
