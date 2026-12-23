import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { UnitResources } from './UnitResources';

const link = {
  id: 'r1',
  kind: 'LINK',
  title: 'Grammar guide',
  url: 'https://example.org/g',
  note: 'Chapter 2',
  addedBy: 'Ravi',
  addedAt: '2026-12-01T00:00:00Z',
  mine: true,
};

describe('UnitResources', () => {
  it('lists resources, adds a link only with an https address, and takes one down', async () => {
    const calls = stubFetch((_url, init) =>
      init.method === 'POST'
        ? { status: 201, body: link }
        : init.method === 'DELETE'
          ? { body: link }
          : { body: [link, { ...link, id: 'r2', title: 'Reader', mine: false, url: null, kind: 'BOOK' }] },
    );
    const { container } = renderWithApp(<UnitResources unitId="u1" unitTitle="Unit 1" canWrite />);
    const a = await screen.findByRole('link', { name: 'Grammar guide' });
    expect(a).toHaveAttribute('href', 'https://example.org/g');
    expect(screen.queryByRole('button', { name: 'Take down Reader' })).not.toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    const add = screen.getByRole('button', { name: 'Add the resource' });
    await userEvent.type(screen.getByLabelText('Resource title'), 'Quiz site');
    await userEvent.type(screen.getByLabelText(/^Address/), 'http://insecure.example');
    expect(add).toBeDisabled();
    await userEvent.clear(screen.getByLabelText(/^Address/));
    await userEvent.type(screen.getByLabelText(/^Address/), 'https://quiz.example');
    await userEvent.click(add);
    const post = calls.find((c) => c.init.method === 'POST')!;
    expect(JSON.parse(String(post.init.body))).toMatchObject({
      kind: 'LINK',
      title: 'Quiz site',
      url: 'https://quiz.example',
    });
    await userEvent.click(screen.getByRole('button', { name: 'Take down Grammar guide' }));
    expect(
      calls.some((c) => c.init.method === 'DELETE' && c.url.endsWith('/curriculum-unit-resources/r1')),
    ).toBe(true);
  });

  it('has no form for people who cannot write', async () => {
    stubFetch(() => ({ body: [] }));
    renderWithApp(<UnitResources unitId="u1" unitTitle="Unit 1" canWrite={false} />);
    expect(await screen.findByText('No resources yet.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Add the resource' })).not.toBeInTheDocument();
  });
});
