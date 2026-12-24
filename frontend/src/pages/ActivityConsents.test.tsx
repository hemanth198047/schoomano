import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { ActivityConsents } from './ActivityConsents';

describe('ActivityConsents', () => {
  it('lists the latest guardian answers', async () => {
    stubFetch(() => ({
      body: [
        {
          studentId: 's1',
          name: 'Anaya',
          decision: 'GIVEN',
          note: null,
          decidedAt: '2026-12-20T10:00:00Z',
          member: true,
        },
        {
          studentId: 's2',
          name: 'Vivaan',
          decision: 'DECLINED',
          note: 'Too busy',
          decidedAt: '2026-12-21T10:00:00Z',
          member: false,
        },
      ],
    }));
    renderWithApp(<ActivityConsents activityId="a1" />);
    expect(await screen.findByText(/consent given/)).toBeInTheDocument();
    expect(screen.getByText(/consent declined/)).toBeInTheDocument();
    expect(screen.getByText(/Too busy/)).toBeInTheDocument();
  });
  it('says so when nobody has answered', async () => {
    stubFetch(() => ({ body: [] }));
    renderWithApp(<ActivityConsents activityId="a1" />);
    expect(await screen.findByText(/No guardian has answered yet/)).toBeInTheDocument();
  });
});
