import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { AiAssistPanel } from './AiAssistPanel';

const draft = {
  id: 'd1',
  kind: 'NOTICE_DRAFT',
  output: 'Dear parents, sports day is on Friday.',
  status: 'SUGGESTED',
  createdAt: '2026-12-24T10:00:00Z',
};
const server = (enabled: boolean, connected: boolean) => (url: string, init: { method?: string }) => {
  if (url.endsWith('/ai/status')) return { body: { enabled, providerConnected: connected } };
  if (url.endsWith('/ai/suggestions') && init.method === 'POST') return { status: 201, body: draft };
  if (url.endsWith('/accept') || url.endsWith('/discard')) return { body: { ...draft, status: 'ACCEPTED' } };
  return { status: 404, body: { code: 'not_found', detail: 'no' } };
};

describe('AiAssistPanel', () => {
  it('shows nothing when the school has not switched it on', async () => {
    const calls = stubFetch(server(false, true));
    const { container } = renderWithApp(<AiAssistPanel />);
    await new Promise((r) => setTimeout(r, 50));
    expect(calls.some((c) => c.url.endsWith('/ai/status'))).toBe(true);
    expect(container.textContent).toBe('');
  });

  it('shows nothing when no service is connected', async () => {
    stubFetch(server(true, false));
    const { container } = renderWithApp(<AiAssistPanel />);
    await new Promise((r) => setTimeout(r, 50));
    expect(container.textContent).toBe('');
  });

  it('asks for a draft from typed text and lets the person decide', async () => {
    const calls = stubFetch(server(true, true));
    const { container } = renderWithApp(<AiAssistPanel />);
    await userEvent.type(await screen.findByLabelText('Your points or text'), 'sports day friday');
    await userEvent.click(screen.getByRole('button', { name: 'Get a draft' }));
    expect(await screen.findByText(/sports day is on Friday/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(screen.getByRole('button', { name: 'Discard' }));
    expect(calls.some((c) => c.url.endsWith('/ai/suggestions/d1/discard'))).toBe(true);
    expect(screen.queryByText(/sports day is on Friday/)).toBeNull();
  });
});
