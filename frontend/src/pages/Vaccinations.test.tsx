import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { Vaccinations } from './Vaccinations';

const mmr = {
  id: 'v1',
  vaccine: 'MMR',
  dose: 'Dose 1',
  givenOn: '2026-01-10',
  batchNumber: 'B-4471',
  note: null,
  recordedBy: 'Nisha',
  voided: false,
  voidReason: null,
};

describe('Vaccinations', () => {
  it('lists records, adds one and voids a wrong one with a reason', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/void')) return { body: { ...mmr, voided: true, voidReason: 'Wrong child' } };
      if (init.method === 'POST') return { status: 201, body: mmr };
      return { body: [mmr] };
    });
    renderWithApp(<Vaccinations studentId="st1" />);
    expect(await screen.findByText('MMR')).toBeInTheDocument();
    expect(screen.getByText(/batch B-4471/)).toBeInTheDocument();

    await userEvent.type(screen.getByLabelText(/^Vaccine/), 'Polio');
    await userEvent.click(screen.getByRole('button', { name: 'Add vaccination' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Enter the vaccine and the date');
    await userEvent.type(screen.getByLabelText(/Date given/), '2026-02-01');
    await userEvent.click(screen.getByRole('button', { name: 'Add vaccination' }));
    const add = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/vaccinations'))!;
    expect(JSON.parse(String(add.init.body))).toEqual({ vaccine: 'Polio', givenOn: '2026-02-01' });

    await userEvent.click(screen.getByRole('button', { name: /Void MMR/ }));
    await userEvent.type(screen.getByLabelText(/Why is this record wrong/), 'short');
    await userEvent.click(screen.getByRole('button', { name: 'Void record' }));
    expect(screen.getByRole('alert')).toHaveTextContent('at least 10 characters');
    await userEvent.clear(screen.getByLabelText(/Why is this record wrong/));
    await userEvent.type(screen.getByLabelText(/Why is this record wrong/), 'Entered for the wrong child');
    await userEvent.click(screen.getByRole('button', { name: 'Void record' }));
    expect(calls.some((c) => c.url.endsWith('/vaccinations/v1/void'))).toBe(true);
  });
});
