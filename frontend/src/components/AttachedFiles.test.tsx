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

  const file = (n: number) => ({
    id: `f${n}`,
    fileName: `doc${n}.pdf`,
    contentType: 'application/pdf',
    sizeBytes: 10,
    by: 'Asha',
    at: '2026-12-01T00:00:00Z',
  });

  it('uploads a chosen file and shows the list again', async () => {
    let listed = [file(1)];
    const calls = stubFetch((_url, init) => {
      if (init.method === 'POST') {
        listed = [...listed, file(2)];
        return { status: 201, body: file(2) };
      }
      return { body: listed };
    });
    const user = userEvent.setup();
    renderWithApp(<AttachedFiles path="/api/v1/x/files" what="the case" canAdd />);
    await user.click(screen.getByRole('button', { name: 'Files for the case' }));
    await screen.findByRole('button', { name: 'Download doc1.pdf' });
    await user.upload(
      screen.getByLabelText(/Add a file to the case/),
      new File(['x'], 'doc2.pdf', { type: 'application/pdf' }),
    );
    expect(await screen.findByRole('button', { name: 'Download doc2.pdf' })).toBeInTheDocument();
    expect(calls.some((c) => c.init.method === 'POST' && c.init.body instanceof FormData)).toBe(true);
  });

  it('shows the reason when the server refuses a file', async () => {
    stubFetch((_url, init) =>
      init.method === 'POST'
        ? {
            status: 400,
            body: { code: 'file_rejected', detail: 'Only PDF, PNG or JPEG files are accepted.' },
          }
        : { body: [] },
    );
    const user = userEvent.setup();
    renderWithApp(<AttachedFiles path="/api/v1/x/files" what="the case" canAdd />);
    await user.click(screen.getByRole('button', { name: 'Files for the case' }));
    expect(await screen.findByText('No files yet.')).toBeInTheDocument();
    await user.upload(
      screen.getByLabelText(/Add a file to the case/),
      new File(['x'], 'a.pdf', { type: 'application/pdf' }),
    );
    expect(await screen.findByRole('alert')).toHaveTextContent('Only PDF, PNG or JPEG files are accepted.');
  });

  it('stops offering uploads at five files', async () => {
    stubFetch(() => ({ body: [1, 2, 3, 4, 5].map(file) }));
    const user = userEvent.setup();
    renderWithApp(<AttachedFiles path="/api/v1/x/files" what="the case" canAdd />);
    await user.click(screen.getByRole('button', { name: 'Files for the case' }));
    await screen.findByRole('button', { name: 'Download doc5.pdf' });
    expect(screen.queryByLabelText(/Add a file/)).not.toBeInTheDocument();
  });

  it('says so when the list cannot be loaded', async () => {
    stubFetch(() => ({ status: 404, body: { code: 'not_found', detail: 'That was not found.' } }));
    const user = userEvent.setup();
    renderWithApp(<AttachedFiles path="/api/v1/x/files" what="the case" canAdd />);
    await user.click(screen.getByRole('button', { name: 'Files for the case' }));
    expect(await screen.findByRole('alert')).toBeInTheDocument();
  });

  it('downloads a file through the server and reports a failed download', async () => {
    let fail = false;
    const calls = stubFetch((url) =>
      url.endsWith('/f1')
        ? fail
          ? { status: 404, body: { code: 'not_found', detail: 'Gone.' } }
          : { body: 'bytes' }
        : { body: [file(1)] },
    );
    URL.createObjectURL = () => 'blob:x';
    URL.revokeObjectURL = () => undefined;
    const user = userEvent.setup();
    renderWithApp(<AttachedFiles path="/api/v1/x/files" what="the case" canAdd={false} />);
    await user.click(screen.getByRole('button', { name: 'Files for the case' }));
    await user.click(await screen.findByRole('button', { name: 'Download doc1.pdf' }));
    expect(calls.some((c) => c.url.endsWith('/api/v1/x/files/f1'))).toBe(true);
    fail = true;
    await user.click(screen.getByRole('button', { name: 'Download doc1.pdf' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Gone.');
  });
});
