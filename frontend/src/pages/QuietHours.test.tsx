import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { renderWithApp, stubFetch } from '../test/render';
import { QuietHours } from './QuietHours';

describe('QuietHours', () => {
  it('shows the current window and saves a new one', async () => {
    const calls = stubFetch((_url, init) => {
      if (init.method === 'PUT') return { body: { from: '22:00', to: '06:30', custom: true } };
      return { body: { from: '21:00', to: '07:00', custom: false } };
    });
    renderWithApp(<QuietHours />);
    const from = await screen.findByLabelText('Quiet from');
    expect(from).toHaveValue('21:00');
    await userEvent.clear(from);
    await userEvent.type(from, '22:00');
    await userEvent.clear(screen.getByLabelText('Quiet until'));
    await userEvent.type(screen.getByLabelText('Quiet until'), '06:30');
    await userEvent.click(screen.getByRole('button', { name: 'Save quiet hours' }));
    expect(await screen.findByText(/Saved\./)).toBeInTheDocument();
    const put = calls.find((c) => c.init.method === 'PUT')!;
    expect(JSON.parse(String(put.init.body))).toEqual({ from: '22:00', to: '06:30' });
  });

  it('refuses an empty window without asking the server', async () => {
    const calls = stubFetch(() => ({ body: { from: '21:00', to: '07:00', custom: false } }));
    renderWithApp(<QuietHours />);
    await screen.findByLabelText('Quiet from');
    await userEvent.clear(screen.getByLabelText('Quiet until'));
    await userEvent.type(screen.getByLabelText('Quiet until'), '21:00');
    await userEvent.click(screen.getByRole('button', { name: 'Save quiet hours' }));
    expect(screen.getByRole('alert')).toHaveTextContent('must be different');
    expect(calls.some((c) => c.init.method === 'PUT')).toBe(false);
  });
});
