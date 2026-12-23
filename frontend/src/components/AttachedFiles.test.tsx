import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { axeViolations, renderWithApp, stubFetch } from '../test/render';
import { AttachedFiles } from './AttachedFiles';

describe('AttachedFiles', () => {
  it('lists files and offers an upload only to those who may add', async () => {
    stubFetch(() => ({
      body: [
        {
          id: 'f1',
          fileName: 'birth.pdf',
          contentType: 'application/pdf',
          sizeBytes: 10,
          by: 'Asha',
          at: '2026-12-01T00:00:00Z',
        },
      ],
    }));
    const user = userEvent.setup();
    const { container, unmount } = renderWithApp(
      <AttachedFiles path="/api/v1/x/files" what="the application" canAdd />,
    );
    await user.click(screen.getByRole('button', { name: 'Files for the application' }));
    expect(await screen.findByRole('button', { name: 'Download birth.pdf' })).toBeInTheDocument();
    expect(screen.getByLabelText(/Add a file to the application/)).toBeInTheDocument();
    expect(await axeViolations(container)).toEqual([]);
    unmount();
    renderWithApp(<AttachedFiles path="/api/v1/x/files" what="the application" canAdd={false} />);
    await user.click(screen.getByRole('button', { name: 'Files for the application' }));
    expect(await screen.findByRole('button', { name: 'Download birth.pdf' })).toBeInTheDocument();
    expect(screen.queryByLabelText(/Add a file/)).not.toBeInTheDocument();
  });
});
