import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { GuardianHealthSummary } from './GuardianHealthSummary';

const summary = {
  studentId: 's1',
  bloodGroup: 'O+',
  allergies: 'Peanuts',
  conditions: null,
  medicines: null,
  emergencyFlag: 'Carries EpiPen',
  updatedAt: null,
};

describe('GuardianHealthSummary', () => {
  it('shows what the school holds, read only, when the school has switched it on', async () => {
    stubFetch(() => ({ body: summary }));
    const { container } = renderWithApp(<GuardianHealthSummary studentId="s1" childName="Anaya" />);
    expect(await screen.findByText('Peanuts')).toBeInTheDocument();
    expect(screen.getAllByText('Not recorded').length).toBe(2);
    expect(screen.queryByRole('button')).toBeNull();
    expect(await axeViolations(container)).toEqual([]);
  });

  it('shows nothing when the school has not switched it on', async () => {
    stubFetch(() => ({ status: 404, body: { code: 'not_found', detail: 'no' } }));
    const { container } = renderWithApp(<GuardianHealthSummary studentId="s1" childName="Anaya" />);
    await new Promise((r) => setTimeout(r, 50));
    expect(container.textContent).toBe('');
  });
});
