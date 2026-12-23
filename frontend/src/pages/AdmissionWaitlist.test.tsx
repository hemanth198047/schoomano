import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { AdmissionItem } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { WaitlistControls } from './AdmissionWaitlist';

const item: AdmissionItem = {
  id: 'a1',
  yearId: 'y',
  gradeLevelId: 'g',
  gradeName: 'Grade 6',
  programmeCode: 'CBSE',
  childName: 'Asha',
  dateOfBirth: null,
  guardianName: 'Meera',
  guardianMobile: '98450 00000',
  guardianEmail: null,
  source: 'WALK_IN',
  notes: null,
  status: 'APPLIED',
  studentId: null,
  createdAt: '2026-12-01T00:00:00Z',
};

describe('WaitlistControls', () => {
  it('sets a sibling priority with a reason and joins the waitlist', async () => {
    const calls = stubFetch(() => ({ body: {} }));
    const user = userEvent.setup();
    const { container } = renderWithApp(
      <WaitlistControls item={item} canManage onChanged={() => undefined} />,
    );
    expect(await axeViolations(container)).toEqual([]);
    await user.selectOptions(screen.getByLabelText('Priority'), 'SIBLING');
    const save = screen.getByRole('button', { name: 'Save priority' });
    expect(save).toBeDisabled();
    await user.type(screen.getByLabelText(/Why/), 'Sister in Grade 4');
    await user.click(save);
    expect(JSON.parse(String(calls.find((c) => c.url.endsWith('/priority'))?.init.body))).toEqual({
      priority: 'SIBLING',
      note: 'Sister in Grade 4',
    });
    await user.click(screen.getByRole('button', { name: 'Put on the waitlist' }));
    expect(calls.some((c) => c.url.endsWith('/waitlist'))).toBe(true);
  });

  it('shows a waitlisted sibling and hides the controls from people who cannot manage', () => {
    renderWithApp(
      <WaitlistControls
        item={{
          ...item,
          priority: 'SIBLING',
          priorityNote: 'Sister in Grade 4',
          waitlistedAt: '2026-12-02T00:00:00Z',
        }}
        canManage={false}
        onChanged={() => undefined}
      />,
    );
    expect(screen.getByText('On the waitlist')).toBeInTheDocument();
    expect(screen.getByText('Sibling at the school')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save priority' })).not.toBeInTheDocument();
  });
});
