import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { SafeguardingEmergency } from './SafeguardingEmergency';

const ID = '4a000000-0000-4000-8000-0000000000aa';

describe('SafeguardingEmergency', () => {
  it('asks for a reason, requests emergency access and then shows the report', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/break-glass') && init.method === 'POST')
        return { status: 201, body: { expiresAt: '2026-12-23T10:00:00Z' } };
      if (url.includes('/safeguarding-reports/'))
        return {
          body: {
            summary: {
              id: ID,
              studentId: 's',
              studentName: 'Anaya',
              category: 'EMOTIONAL',
              severity: 'HIGH',
              status: 'REPORTED',
              reportedAt: '2026-12-23T08:00:00Z',
              triageDueAt: '2026-12-23T12:00:00Z',
              triageOverdue: false,
            },
            description: 'Seen crying alone',
            occurredOn: null,
            reportedBy: 'Ravi',
            actions: [],
            referrals: [],
            team: [],
          },
        };
      return { status: 404, body: { code: 'not_found', detail: 'no' } };
    });
    const user = userEvent.setup();
    const { container } = renderWithApp(<SafeguardingEmergency />);
    await user.click(screen.getByRole('button', { name: 'Open a report in an emergency' }));
    const go = screen.getByRole('button', { name: 'Open the report in an emergency' });
    expect(go).toBeDisabled();
    expect(await axeViolations(container)).toEqual([]);
    await user.type(screen.getByLabelText(/Report reference/), ID);
    await user.type(
      screen.getByLabelText(/Why do you need it/),
      'The lead is away and a child told me they are unsafe',
    );
    await user.click(go);
    expect(await screen.findByText('Seen crying alone')).toBeInTheDocument();
    const post = calls.find((c) => c.url.endsWith('/break-glass'));
    expect(JSON.parse(String(post?.init.body))).toMatchObject({
      resourceType: 'safeguarding_case',
      resourceId: ID,
      minutes: 60,
    });
  });
});
