import { useCallback, useEffect, useState } from 'react';
import { ScrollView, TextInput, View } from 'react-native';
import { ApiError, type Client } from '../core/api';
import {
  checkIn,
  checkOut,
  dueLine,
  gateCampuses,
  insideLine,
  loadGate,
  type Due,
  type GateView,
  type Inside,
} from '../core/gate';
import type { Me } from '../core/types';
import { Body, Button, Card, Heading, Notice, colors } from '../ui';

const oops = (e: unknown) => (e instanceof ApiError ? e.detail : 'Something went wrong.');

/** The front gate on a phone: who is due today, check them in, and check people out as they leave. */
export function GateDesk({
  client,
  me,
  onBack,
  onSignOut,
}: {
  client: Client;
  me: Me;
  onBack?: () => void;
  onSignOut: () => void;
}) {
  const [campuses, setCampuses] = useState<{ id: string; name: string }[] | null>(null);
  const [campusId, setCampusId] = useState<string | null>(null);
  const [view, setView] = useState<GateView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);

  useEffect(() => {
    gateCampuses(client, me)
      .then((c) => {
        setCampuses(c);
        setCampusId(c[0]?.id ?? null);
      })
      .catch((e: unknown) => setError(oops(e)));
  }, [client, me]);

  const load = useCallback(async () => {
    if (!campusId) return;
    setError(null);
    try {
      setView(await loadGate(client, campusId));
    } catch (e) {
      setError(oops(e));
    }
  }, [client, campusId]);
  useEffect(() => {
    void load();
  }, [load]);

  return (
    <ScrollView contentContainerStyle={{ padding: 16 }}>
      <Heading>Front gate</Heading>
      {campuses && campuses.length > 1 && (
        <View>
          {campuses.map((c) => (
            <Button key={c.id} label={c.name} quiet={c.id !== campusId} onPress={() => setCampusId(c.id)} />
          ))}
        </View>
      )}
      {campuses?.length === 0 && <Body>You do not run a gate at any campus.</Body>}
      {error && <Notice kind="error">{error}</Notice>}
      {done && <Notice kind="info">{done}</Notice>}
      {!view && campusId && !error && <Body muted>Loading…</Body>}
      {view && (
        <>
          <Heading>Due today</Heading>
          {view.due.length === 0 && <Body muted>Nobody else is due today.</Body>}
          {view.due.map((d) => (
            <DueGuest
              key={d.arrivePath}
              client={client}
              due={d}
              onDone={(t) => {
                setDone(t);
                void load();
              }}
              onError={setError}
            />
          ))}
          <Heading>Inside now</Heading>
          {view.inside.length === 0 && <Body muted>Nobody is inside.</Body>}
          {view.inside.map((v) => (
            <InsideGuest
              key={v.id}
              client={client}
              visit={v}
              onDone={(t) => {
                setDone(t);
                void load();
              }}
              onError={setError}
            />
          ))}
        </>
      )}
      <View style={{ height: 12 }} />
      <Button label="Refresh" quiet onPress={() => void load()} />
      {onBack && <Button label="Back" quiet onPress={onBack} />}
      <Button label="Sign out" quiet onPress={onSignOut} />
    </ScrollView>
  );
}

function DueGuest({
  client,
  due,
  onDone,
  onError,
}: {
  client: Client;
  due: Due;
  onDone: (text: string) => void;
  onError: (message: string | null) => void;
}) {
  const [badge, setBadge] = useState('');
  const [busy, setBusy] = useState(false);
  async function go() {
    setBusy(true);
    onError(null);
    try {
      await checkIn(client, due, badge);
      onDone(`Checked in: ${due.visitorName}`);
    } catch (e) {
      onError(oops(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <Card>
      <Body strong>{dueLine(due)}</Body>
      <TextInput
        accessibilityLabel={`Badge for ${due.visitorName}`}
        placeholder="Badge number (optional)"
        value={badge}
        onChangeText={setBadge}
        style={{
          borderWidth: 1,
          borderColor: colors.line,
          borderRadius: 8,
          padding: 12,
          marginVertical: 8,
          backgroundColor: '#fff',
          color: colors.ink,
        }}
      />
      <Button label={`Check in ${due.visitorName}`} busy={busy} onPress={() => void go()} />
    </Card>
  );
}

function InsideGuest({
  client,
  visit,
  onDone,
  onError,
}: {
  client: Client;
  visit: Inside;
  onDone: (text: string) => void;
  onError: (message: string | null) => void;
}) {
  const [busy, setBusy] = useState(false);
  async function go() {
    setBusy(true);
    onError(null);
    try {
      await checkOut(client, visit.id);
      onDone(`Checked out: ${visit.visitorName}`);
    } catch (e) {
      onError(oops(e));
    } finally {
      setBusy(false);
    }
  }
  return (
    <Card>
      <Body strong>{insideLine(visit)}</Body>
      <Button label={`Check out ${visit.visitorName}`} busy={busy} onPress={() => void go()} />
    </Card>
  );
}
