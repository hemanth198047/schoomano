import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { FileStoragePanel } from './FileStoragePanel';

describe('FileStoragePanel', () => {
  it('shows where files are kept and switches the school to the volume', async () => {
    const calls = stubFetch((_url, init) => {
      if (init?.method === 'PUT') return { body: {} };
      return {
        body: { backend: 'DATABASE', filesystemAvailable: true, databaseFiles: 3, filesystemFiles: 0 },
      };
    });
    const { container } = renderWithApp(<FileStoragePanel />);
    expect(await screen.findByText(/in the school database/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    await userEvent.click(screen.getByRole('button', { name: 'Keep new files on the file volume' }));
    const put = calls.find((c) => c.init.method === 'PUT')!;
    expect(JSON.parse(String(put.init.body))).toEqual({ backend: 'FILESYSTEM' });
  });

  it('offers no volume when the operator has not set one up', async () => {
    stubFetch(() => ({
      body: { backend: 'DATABASE', filesystemAvailable: false, databaseFiles: 0, filesystemFiles: 0 },
    }));
    renderWithApp(<FileStoragePanel />);
    expect(await screen.findByText(/has not been set up/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /file volume/ })).toBeNull();
  });
});
