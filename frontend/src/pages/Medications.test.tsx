import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { Medications } from './Medications';

const med = {
  id: 'm1',
  medicine: 'Salbutamol',
  dose: '2 puffs',
  schedule: 'When wheezing',
  startOn: '2026-12-01',
  endOn: null,
  consentNote: 'Mother agreed by phone',
  status: 'ACTIVE',
  recordedBy: 'Nisha',
  stopReason: null,
  doses: [],
};

describe('Medications', () => {
  it('adds a medication, records a dose and stops it with a reason', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/stop'))
        return { body: { ...med, status: 'STOPPED', stopReason: 'Course finished' } };
      if (url.endsWith('/doses')) return { status: 201, body: med };
      if (init.method === 'POST') return { status: 201, body: med };
      return { body: [med] };
    });
    renderWithApp(<Medications studentId="st1" />);
    expect(await screen.findByText('Salbutamol')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: 'Add medication' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Enter the medicine');
    await userEvent.type(screen.getByLabelText(/^Medicine/), 'Insulin');
    await userEvent.type(screen.getByLabelText(/^Dose/), '4 units');
    await userEvent.type(screen.getByLabelText(/When it is given/), 'Before lunch');
    await userEvent.type(screen.getByLabelText(/Starts on/), '2026-12-16');
    await userEvent.click(screen.getByRole('button', { name: 'Add medication' }));
    expect(screen.getByRole('alert')).toHaveTextContent('consent');
    await userEvent.type(screen.getByLabelText(/How the family consented/), 'Signed form on file');
    await userEvent.click(screen.getByRole('button', { name: 'Add medication' }));
    const add = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/medications'))!;
    expect(JSON.parse(String(add.init.body))).toEqual({
      medicine: 'Insulin',
      dose: '4 units',
      schedule: 'Before lunch',
      startOn: '2026-12-16',
      consentNote: 'Signed form on file',
    });

    await userEvent.click(screen.getByRole('button', { name: 'Given: Salbutamol' }));
    const dose = calls.find((c) => c.url.endsWith('/medications/m1/doses'))!;
    expect(JSON.parse(String(dose.init.body))).toEqual({ outcome: 'GIVEN' });

    await userEvent.click(screen.getByRole('button', { name: 'Stop Salbutamol' }));
    await userEvent.type(screen.getByLabelText(/Why is it stopped/), 'no');
    await userEvent.click(screen.getByRole('button', { name: 'Stop medication' }));
    expect(screen.getByRole('alert')).toHaveTextContent('at least 5 characters');
    await userEvent.clear(screen.getByLabelText(/Why is it stopped/));
    await userEvent.type(screen.getByLabelText(/Why is it stopped/), 'Course finished');
    await userEvent.click(screen.getByRole('button', { name: 'Stop medication' }));
    expect(calls.some((c) => c.url.endsWith('/medications/m1/stop'))).toBe(true);
  });
});
