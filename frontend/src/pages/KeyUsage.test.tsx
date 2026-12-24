import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import type { ApiKey } from '../api/types';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { KeyUsage } from './KeyUsage';

const key: ApiKey = {
  id: 'k1',
  name: 'Canteen',
  hint: 'abcd',
  createdAt: '2026-12-01T00:00:00Z',
  expiresAt: '2027-12-01T00:00:00Z',
  lastUsedAt: null,
  revokedAt: null,
  status: 'ACTIVE',
  createdBy: null,
};

describe('KeyUsage', () => {
  it('shows hours served and refused, and changes the limit', async () => {
    const calls = stubFetch((url) =>
      url.endsWith('/usage')
        ? {
            body: {
              hourlyLimit: 1000,
              requestsThisHour: 12,
              hours: [{ hour: '2026-12-23T04:00:00Z', requests: 40, blocked: 3 }],
            },
          }
        : { body: {} },
    );
    const { container } = renderWithApp(<KeyUsage k={key} onChanged={() => undefined} />);
    await userEvent.click(screen.getByRole('button', { name: 'Usage of Canteen' }));
    expect(await screen.findByText(/40 served, 3 refused/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    const save = screen.getByRole('button', { name: 'Change the limit' });
    expect(save).toBeDisabled();
    await userEvent.type(screen.getByLabelText(/^New hourly limit/), '2500');
    await userEvent.click(save);
    const post = calls.find((c) => c.url.endsWith('/api-keys/k1/limit'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({ hourlyLimit: 2500 });
  });

  it('holds a key to the parts of the system that are ticked', async () => {
    const calls = stubFetch((url) =>
      url.endsWith('/usage') ? { body: { hourlyLimit: 1000, requestsThisHour: 0, hours: [] } } : { body: {} },
    );
    renderWithApp(<KeyUsage k={key} onChanged={() => undefined} />);
    await userEvent.click(screen.getByRole('button', { name: 'Usage of Canteen' }));
    await userEvent.click(await screen.findByLabelText('Fees'));
    await userEvent.click(screen.getByLabelText('Attendance'));
    await userEvent.click(screen.getByRole('button', { name: 'Save the parts for Canteen' }));
    const post = calls.find((c) => c.url.endsWith('/api-keys/k1/scopes'))!;
    expect(JSON.parse(String(post.init.body))).toEqual({ scopes: ['fees', 'attendance'] });
  });
});
