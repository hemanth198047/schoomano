import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { GuardianDecisions } from './GuardianDecisions';

describe('GuardianDecisions', () => {
  it('asks for a reason and a date when holding back, and records the decision', async () => {
    const calls = stubFetch(() => ({ status: 201, body: {} }));
    const { container } = renderWithApp(
      <GuardianDecisions id="r1" decisions={[]} closed={false} severe onSaved={() => undefined} />,
    );
    expect(screen.getByText(/One is needed before this can be closed/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.selectOptions(screen.getByLabelText('Decision'), 'WITHHELD');
    const save = screen.getByRole('button', { name: 'Record decision' });
    expect(save).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/^Reason/), 'A parent may be the person of concern');
    await userEvent.type(screen.getByLabelText(/^Look at this again on/), '2026-12-31');
    await userEvent.click(save);
    const post = calls.find((c) => c.url.endsWith('/guardian-decisions'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({
      decision: 'WITHHELD',
      reason: 'A parent may be the person of concern',
      reviewOn: '2026-12-31',
    });
  });

  it('shows earlier decisions and flags a review that is due, with no form once closed', () => {
    renderWithApp(
      <GuardianDecisions
        id="r1"
        decisions={[
          {
            decision: 'WITHHELD',
            reason: 'Parent may be involved',
            reviewOn: '2026-12-01',
            by: 'Farah',
            at: '2026-11-20T10:00:00Z',
            reviewOverdue: true,
          },
        ]}
        closed
        severe
        onSaved={() => undefined}
      />,
    );
    expect(screen.getByText('Held back')).toBeInTheDocument();
    expect(screen.getByText('Review is due')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Record decision' })).not.toBeInTheDocument();
  });
});
