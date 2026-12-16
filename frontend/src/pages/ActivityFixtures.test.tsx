import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { ActivityFixtures } from './ActivityFixtures';

describe('ActivityFixtures', () => {
  it('schedules a fixture and records a result', async () => {
    let list: unknown[] = [];
    const posts: { url: string; body: unknown }[] = [];
    stubFetch((url, init) => {
      if (init.method === 'POST') {
        posts.push({ url, body: JSON.parse(String(init.body)) });
        list = [
          {
            id: 'f1',
            fixtureOn: '2026-12-10',
            opponent: 'Hill School',
            venue: null,
            homeAway: 'HOME',
            status: url.includes('/result') ? 'PLAYED' : 'SCHEDULED',
            ourScore: url.includes('/result') ? 3 : null,
            theirScore: url.includes('/result') ? 1 : null,
            outcome: url.includes('/result') ? 'WON' : null,
            cancelReason: null,
          },
        ];
        return { status: 201, body: {} };
      }
      return { body: list };
    });
    const user = userEvent.setup();
    renderWithApp(<ActivityFixtures activityId="a1" manage />);
    await screen.findByText('No fixtures yet.');
    await user.type(screen.getByLabelText('Fixture date'), '2026-12-10');
    await user.type(screen.getByLabelText('Opponent'), 'Hill School');
    await user.click(screen.getByRole('button', { name: 'Add fixture' }));
    await user.click(await screen.findByRole('button', { name: 'Record result v Hill School' }));
    await user.type(screen.getByLabelText('Our score'), '3');
    await user.type(screen.getByLabelText('Their score'), '1');
    await user.click(screen.getByRole('button', { name: 'Save result' }));
    expect(await screen.findByText('Won 3–1')).toBeInTheDocument();
    expect(posts[0]?.url).toContain('/activities/a1/fixtures');
    expect(posts[1]).toEqual({
      url: expect.stringContaining('/activity-fixtures/f1/result'),
      body: { ourScore: 3, theirScore: 1 },
    });
  });

  it('shows fixtures but no controls to someone who cannot manage', async () => {
    stubFetch(() => ({
      body: [
        {
          id: 'f1',
          fixtureOn: '2026-12-10',
          opponent: 'Hill School',
          venue: null,
          homeAway: 'AWAY',
          status: 'CANCELLED',
          ourScore: null,
          theirScore: null,
          outcome: null,
          cancelReason: 'Ground flooded',
        },
      ],
    }));
    renderWithApp(<ActivityFixtures activityId="a1" manage={false} />);
    expect(await screen.findByText('Cancelled: Ground flooded')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Add fixture' })).not.toBeInTheDocument();
  });
});
