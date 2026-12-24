import { useState, type FormEvent } from 'react';
import { AttachedFiles } from '../components/AttachedFiles';
import { ApiError, apiRequest } from '../api/client';
import type {
  AcademicStructure,
  Campus,
  InboxItem,
  Me,
  NoticeTemplate,
  ScheduledNotice,
  SentNotice,
} from '../api/types';
import { useApiSession } from '../app/session';
import { useApiResource } from '../app/useApiResource';
import { AiAssistPanel } from '../components/AiAssistPanel';
import { Button } from '../components/Button';
import { Field } from '../components/Field';
import { PageHeader } from '../components/PageHeader';
import { EmptyState, ErrorState, LoadingState } from '../components/States';
import { StatusBadge } from '../components/StatusBadge';
import { NoticePreferences } from './NoticePreferences';
import { QuietHours } from './QuietHours';
import { formatDateTime, localInputToIsoIst } from '../lib/format';

const OFFICE = ['group_admin', 'campus_admin', 'principal'];
const STAFF = [...OFFICE, 'teacher'];

/** Who may write notices; the server enforces NOTICE_SEND regardless. */
export const canSend = (me: Me) => me.roles.some((r) => STAFF.includes(r.roleKey));
export const isOffice = (me: Me) => me.roles.some((r) => OFFICE.includes(r.roleKey));

export function NoticesPage({
  me,
  campuses,
  selectedCampusId,
}: {
  me: Me;
  campuses: Campus[];
  selectedCampusId: string | null;
}) {
  return (
    <>
      <PageHeader title="Notices" lead="What the school has told you, and what you can tell parents." />
      <Inbox />
      {me.children.length > 0 && <NoticePreferences />}
      {me.roles.some((r) => r.roleKey === 'group_admin') && <QuietHours />}
      {canSend(me) && <Compose me={me} campuses={campuses} selectedCampusId={selectedCampusId} />}
      {canSend(me) && <AiAssistPanel />}
    </>
  );
}

function Inbox() {
  const session = useApiSession();
  const [items, reload] = useApiResource<InboxItem[]>('/api/v1/notices/mine');
  async function markRead(id: string) {
    try {
      await apiRequest(session, `/api/v1/notices/${id}/read`, { method: 'POST' });
    } finally {
      reload();
    }
  }
  return (
    <section aria-labelledby="inbox-h">
      <h2 id="inbox-h">Your inbox</h2>
      {items.status === 'loading' && <LoadingState label="Loading your notices" />}
      {items.status === 'error' && <ErrorState error={items.error} onRetry={reload} />}
      {items.status === 'ready' &&
        (items.data.length === 0 ? (
          <EmptyState title="No notices yet">
            <p>Notices from the school appear here.</p>
          </EmptyState>
        ) : (
          <ul className="plain-list">
            {items.data.map((n) => (
              <li key={n.id}>
                <strong>{n.title}</strong> {!n.read && <StatusBadge tone="info">New</StatusBadge>}
                <br />
                {n.body}
                <br />
                <small className="muted">{formatDateTime(n.receivedAt)}</small>{' '}
                {n.noticeId && (n.fileCount ?? 0) > 0 && (
                  <AttachedFiles path={`/api/v1/notices/${n.noticeId}/files`} what={n.title} canAdd={false} />
                )}
                {!n.read && (
                  <Button
                    variant="quiet"
                    aria-label={`Mark "${n.title}" as read`}
                    onClick={() => void markRead(n.id)}
                  >
                    Mark as read
                  </Button>
                )}
              </li>
            ))}
          </ul>
        ))}
    </section>
  );
}

function Receipts({ noticeId, title }: { noticeId: string; title: string }) {
  const [open, setOpen] = useState(false);
  const [list] = useApiResource<{ name: string; readAt: string | null }[]>(
    open ? `/api/v1/notices/${noticeId}/receipts` : null,
  );
  return (
    <>
      {' '}
      <Button variant="quiet" onClick={() => setOpen(!open)}>
        {open ? 'Hide readers of' : 'Who has read'} {title}
      </Button>
      {open && list.status === 'ready' && (
        <ul aria-label={`Readers of ${title}`}>
          {list.data.map((r, i) => (
            <li key={i}>
              {r.name}: {r.readAt ? `read ${formatDateTime(r.readAt)}` : 'not read yet'}
            </li>
          ))}
        </ul>
      )}
    </>
  );
}

function Compose({
  me,
  campuses,
  selectedCampusId,
}: {
  me: Me;
  campuses: Campus[];
  selectedCampusId: string | null;
}) {
  const session = useApiSession();
  const [chosenCampus, setChosenCampus] = useState<string | null>(null);
  const campusId = selectedCampusId ?? chosenCampus ?? campuses[0]?.id ?? null;
  const [structure] = useApiResource<AcademicStructure>(
    campusId === null ? null : `/api/v1/campuses/${campusId}/academic-structure`,
  );
  const [sent, reloadSent] = useApiResource<SentNotice[]>(
    campusId ? `/api/v1/campuses/${campusId}/notices` : null,
  );
  const [templates, reloadTemplates] = useApiResource<NoticeTemplate[]>(
    campusId ? `/api/v1/campuses/${campusId}/notice-templates` : null,
  );
  const [templateId, setTemplateId] = useState('');
  const [sectionId, setSectionId] = useState('');
  const [familyChild, setFamilyChild] = useState<{ id: string; name: string } | null>(null);
  const [familyQuery, setFamilyQuery] = useState('');
  const [familySearch, setFamilySearch] = useState('');
  const [title, setTitle] = useState('');
  const [body, setBody] = useState('');
  const [sendAt, setSendAt] = useState('');
  const [pending, setPending] = useState<File[]>([]);
  const [moving, setMoving] = useState<string | null>(null);
  const [newTime, setNewTime] = useState('');
  const [scheduled, reloadScheduled] = useApiResource<ScheduledNotice[]>(
    campusId ? `/api/v1/campuses/${campusId}/notices/scheduled` : null,
  );
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const office = isOffice(me);
  const sections =
    structure.status === 'ready'
      ? structure.data.programmes.flatMap((p) =>
          p.grades.flatMap((g) => g.sections.map((s) => ({ id: s.id, label: `${g.name} ${s.code}` }))),
        )
      : [];
  const programmes =
    structure.status === 'ready' ? structure.data.programmes.map((p) => ({ id: p.id, name: p.name })) : [];
  const toFamily = sectionId === 'family';
  const yearId = structure.status === 'ready' ? (structure.data.year?.id ?? null) : null;
  const [foundKids] = useApiResource<{ students: { id: string; displayName: string; schoolRef: string }[] }>(
    toFamily && yearId && familySearch
      ? `/api/v1/academic-years/${yearId}/students?limit=8&q=${encodeURIComponent(familySearch)}`
      : null,
  );
  const ready =
    title.trim().length >= 3 &&
    body.trim().length > 0 &&
    (office || sectionId !== '') &&
    (!toFamily || familyChild !== null);

  async function templateAction(path: string, method: 'POST' | 'DELETE', body?: unknown) {
    setMessage(null);
    setError(null);
    try {
      await apiRequest(session, path, { method, body });
      setMessage(method === 'POST' ? 'Saved as a template.' : 'Template removed.');
      setTemplateId('');
      reloadTemplates();
    } catch (e) {
      setError(e instanceof ApiError ? e.detail : 'Something went wrong. Try again.');
    }
  }

  async function moveScheduled(id: string) {
    setMessage(null);
    setError(null);
    try {
      await apiRequest(session, `/api/v1/notices/scheduled/${id}/time`, {
        method: 'PUT',
        body: { sendAt: localInputToIsoIst(newTime) },
      });
      setMoving(null);
      setNewTime('');
      reloadScheduled();
    } catch (err) {
      setError(err instanceof ApiError ? err.detail : 'Something went wrong.');
    }
  }

  async function cancelScheduled(id: string) {
    setMessage(null);
    setError(null);
    try {
      await apiRequest(session, `/api/v1/notices/scheduled/${id}/cancel`, { method: 'POST' });
      reloadScheduled();
    } catch (err) {
      setError(err instanceof ApiError ? err.detail : 'Something went wrong.');
    }
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setMessage(null);
    setError(null);
    try {
      const r = await apiRequest<{ id?: string; people?: number; scheduled?: boolean }>(
        session,
        `/api/v1/campuses/${campusId}/notices`,
        {
          method: 'POST',
          body: {
            title,
            body,
            sectionId: sectionId && !sectionId.startsWith('p:') && !toFamily ? sectionId : null,
            programmeId: sectionId.startsWith('p:') ? sectionId.slice(2) : null,
            familyOfStudentId: toFamily ? familyChild?.id : null,
            ...(sendAt ? { sendAt: localInputToIsoIst(sendAt) } : {}),
          },
        },
      );
      let failed = 0;
      for (const file of pending) {
        try {
          const form = new FormData();
          form.append('file', file);
          await apiRequest(session, `/api/v1/notices/${r.scheduled ? 'scheduled/' : ''}${r.id}/files`, {
            method: 'POST',
            form,
          });
        } catch {
          failed += 1;
        }
      }
      if (failed > 0)
        setError(
          `${failed} of ${pending.length} files could not be attached. Open the notice's files to add them again.`,
        );
      setPending([]);
      if (r.scheduled) {
        setMessage(`Scheduled for ${formatDateTime(localInputToIsoIst(sendAt))}.`);
        reloadScheduled();
      } else {
        const n = r.people ?? 0;
        setMessage(`Sent to ${n} ${n === 1 ? 'person' : 'people'}.`);
        reloadSent();
      }
      setTitle('');
      setBody('');
      setSendAt('');
    } catch (err) {
      setError(err instanceof ApiError ? err.detail : 'Something went wrong.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <section aria-labelledby="send-h">
      <h2 id="send-h">Write a notice</h2>
      <form className="form" onSubmit={submit} aria-label="Write a notice">
        {selectedCampusId === null && campuses.length > 1 && (
          <Field label="Campus">
            {(p) => (
              <select
                {...p}
                value={campusId ?? ''}
                onChange={(e) => {
                  setChosenCampus(e.target.value);
                  setSectionId('');
                }}
              >
                {campuses.map((c) => (
                  <option key={c.id} value={c.id}>
                    {c.name}
                  </option>
                ))}
              </select>
            )}
          </Field>
        )}
        <Field
          label="To"
          hint="Parents of the children in this class who may receive notices."
          required={!office}
        >
          {(p) => (
            <select {...p} value={sectionId} onChange={(e) => setSectionId(e.target.value)}>
              <option value="">{office ? 'Whole campus' : 'Choose a class'}</option>
              {office && <option value="family">One family…</option>}
              {office &&
                programmes.map((g) => (
                  <option key={g.id} value={`p:${g.id}`}>
                    {`Everyone in ${g.name}`}
                  </option>
                ))}
              {sections.map((s) => (
                <option key={s.id} value={s.id}>
                  {s.label}
                </option>
              ))}
            </select>
          )}
        </Field>
        {toFamily && (
          <div role="group" aria-label="Choose the family">
            {familyChild ? (
              <p>
                {`Family of ${familyChild.name}: their guardians and the guardians of children in the same household.`}{' '}
                <Button variant="quiet" onClick={() => setFamilyChild(null)}>
                  Choose another child
                </Button>
              </p>
            ) : (
              <>
                <Field label="Find the child" hint="Name or school reference">
                  {(p) => (
                    <input {...p} value={familyQuery} onChange={(e) => setFamilyQuery(e.target.value)} />
                  )}
                </Field>
                <p className="form__actions">
                  <Button
                    disabled={familyQuery.trim().length < 2}
                    onClick={() => setFamilySearch(familyQuery.trim())}
                  >
                    Search
                  </Button>
                </p>
                {foundKids.status === 'ready' && (
                  <ul className="plain-list">
                    {foundKids.data.students.map((k) => (
                      <li key={k.id}>
                        {k.displayName} <span className="muted">{k.schoolRef}</span>{' '}
                        <Button
                          variant="quiet"
                          onClick={() => setFamilyChild({ id: k.id, name: k.displayName })}
                        >
                          {`Send to the family of ${k.displayName}`}
                        </Button>
                      </li>
                    ))}
                  </ul>
                )}
              </>
            )}
          </div>
        )}
        {templates.status === 'ready' && templates.data.length > 0 && (
          <Field label="Start from a template" hint="Fills in the title and message; you can change them">
            {(p) => (
              <select
                {...p}
                value={templateId}
                onChange={(e) => {
                  setTemplateId(e.target.value);
                  const t = templates.data.find((x) => x.id === e.target.value);
                  if (t) {
                    setTitle(t.title);
                    setBody(t.body);
                  }
                }}
              >
                <option value="">Write from scratch</option>
                {templates.data.map((t) => (
                  <option key={t.id} value={t.id}>
                    {t.title}
                  </option>
                ))}
              </select>
            )}
          </Field>
        )}
        <Field label="Title" hint="Also sent by SMS, so keep it short and do not name a child." required>
          {(p) => <input {...p} value={title} maxLength={120} onChange={(e) => setTitle(e.target.value)} />}
        </Field>
        <Field label="Message" required>
          {(p) => (
            <textarea
              {...p}
              rows={4}
              value={body}
              maxLength={2000}
              onChange={(e) => setBody(e.target.value)}
            />
          )}
        </Field>
        <p className="form__actions">
          <Button
            variant="quiet"
            disabled={title.trim().length < 3 || body.trim().length === 0}
            onClick={() =>
              void templateAction(`/api/v1/campuses/${campusId}/notice-templates`, 'POST', {
                title: title.trim(),
                body: body.trim(),
              })
            }
          >
            Save as a template
          </Button>{' '}
          {templateId !== '' && (
            <Button
              variant="quiet"
              onClick={() => void templateAction(`/api/v1/notice-templates/${templateId}`, 'DELETE')}
            >
              Remove this template
            </Button>
          )}
        </p>
        <Field
          label="Send later"
          hint="Optional. Leave empty to send now. The people it reaches are worked out when it is sent."
        >
          {(p) => (
            <input {...p} type="datetime-local" value={sendAt} onChange={(e) => setSendAt(e.target.value)} />
          )}
        </Field>
        <Field
          label="Files"
          hint="Optional. Up to 5 PDF, PNG or JPEG files of 5 MB each, sent with the notice."
        >
          {(p) => (
            <input
              {...p}
              type="file"
              multiple
              accept="application/pdf,image/png,image/jpeg"
              onChange={(e) => setPending(Array.from(e.target.files ?? []).slice(0, 5))}
            />
          )}
        </Field>
        {pending.length > 0 && <p className="muted">{pending.map((f) => f.name).join(', ')}</p>}
        <p className="muted">Text messages are not sent between 9 pm and 7 am; they wait until morning.</p>
        <Button type="submit" variant="primary" busy={busy} disabled={!ready}>
          {sendAt ? 'Schedule notice' : 'Send notice'}
        </Button>
        {message && <p role="status">{message}</p>}
        {error && <p role="alert">{error}</p>}
      </form>
      {scheduled.status === 'ready' && scheduled.data.length > 0 && (
        <>
          <h3>Waiting to be sent</h3>
          <ul className="plain-list">
            {scheduled.data.map((n) => (
              <li key={n.id}>
                <strong>{n.title}</strong>, {n.audience},{' '}
                {n.status === 'FAILED' ? 'could not be sent' : 'goes out'} {formatDateTime(n.sendAt)}, written
                by {n.by}{' '}
                <Button variant="quiet" onClick={() => setMoving(moving === n.id ? null : n.id)}>
                  {`Change time for ${n.title}`}
                </Button>{' '}
                <Button variant="quiet" onClick={() => void cancelScheduled(n.id)}>
                  {`Cancel scheduled notice ${n.title}`}
                </Button>
                {n.status === 'SCHEDULED' && (
                  <AttachedFiles path={`/api/v1/notices/scheduled/${n.id}/files`} what={n.title} canAdd />
                )}
                {moving === n.id && (
                  <span>
                    <Field label={`New time for ${n.title}`}>
                      {(p) => (
                        <input
                          {...p}
                          type="datetime-local"
                          value={newTime}
                          onChange={(e) => setNewTime(e.target.value)}
                        />
                      )}
                    </Field>
                    <Button variant="primary" disabled={!newTime} onClick={() => void moveScheduled(n.id)}>
                      {`Save new time for ${n.title}`}
                    </Button>
                  </span>
                )}
              </li>
            ))}
          </ul>
        </>
      )}
      {sent.status === 'ready' && sent.data.length > 0 && (
        <>
          <h3>Sent recently</h3>
          <ul className="plain-list">
            {sent.data.map((n) => (
              <li key={n.id}>
                <strong>{n.title}</strong>, {n.audience}: {n.people} {n.people === 1 ? 'person' : 'people'},
                read by {n.read}, text messages sent {n.smsSent}
                {n.smsWaiting > 0 && `, waiting ${n.smsWaiting}`}
                {n.smsFailed > 0 && `, failed ${n.smsFailed}`}
                {n.smsSkipped > 0 && `, no number ${n.smsSkipped}`}
                <Receipts noticeId={n.id} title={n.title} />
                <AttachedFiles path={`/api/v1/notices/${n.id}/files`} what={n.title} canAdd />
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}
