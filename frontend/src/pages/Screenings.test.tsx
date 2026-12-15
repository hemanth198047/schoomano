import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { Screenings } from './Screenings';

const vision = {
  id: 's1',
  kind: 'VISION',
  result: 'FOLLOW_UP',
  findings: 'Left eye 6/12',
  screenedOn: '2026-01-10',
  recordedBy: 'Nisha',
  voided: false,
  voidReason: null,
};

describe('Screenings', () => {
  it('lists records, adds one and voids a wrong one with a reason', async () => {
    const calls = stubFetch((url, init) => {
      if (url.endsWith('/void')) return { body: { ...vision, voided: true, voidReason: 'Wrong child' } };
      if (init.method === 'POST') return { status: 201, body: vision };
      return { body: [vision] };
    });
    renderWithApp(<Screenings studentId="st1" />);
    expect(await screen.findByText('Left eye 6/12')).toBeInTheDocument();
    expect(screen.getByText('Needs follow-up', { selector: ':not(option)' })).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: 'Add screening' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Enter the date');
    await userEvent.selectOptions(screen.getByLabelText(/^Kind of screening/), 'HEARING');
    await userEvent.type(screen.getByLabelText(/Date of screening/), '2026-02-01');
    await userEvent.selectOptions(screen.getByLabelText(/^Result/), 'FOLLOW_UP');
    await userEvent.click(screen.getByRole('button', { name: 'Add screening' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Say what was found');
    await userEvent.type(screen.getByLabelText(/What was found/), 'Right ear, see an ENT');
    await userEvent.click(screen.getByRole('button', { name: 'Add screening' }));
    const add = calls.find((c) => c.init.method === 'POST' && c.url.endsWith('/screenings'))!;
    expect(JSON.parse(String(add.init.body))).toEqual({
      kind: 'HEARING',
      result: 'FOLLOW_UP',
      findings: 'Right ear, see an ENT',
      screenedOn: '2026-02-01',
    });

    await userEvent.click(screen.getByRole('button', { name: /Void Vision screening/ }));
    await userEvent.type(screen.getByLabelText(/Why is this screening wrong/), 'short');
    await userEvent.click(screen.getByRole('button', { name: 'Void screening' }));
    expect(screen.getByRole('alert')).toHaveTextContent('at least 10 characters');
    await userEvent.clear(screen.getByLabelText(/Why is this screening wrong/));
    await userEvent.type(screen.getByLabelText(/Why is this screening wrong/), 'Entered for the wrong child');
    await userEvent.click(screen.getByRole('button', { name: 'Void screening' }));
    expect(calls.some((c) => c.url.endsWith('/screenings/s1/void'))).toBe(true);
  });
});
