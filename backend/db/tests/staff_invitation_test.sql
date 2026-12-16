-- B138 staff invitations. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into person (id, tenant_id, school_ref, given_name, provenance) values
  ('13000000-0000-4000-8000-0000000008a1', '10000000-0000-4000-8000-000000000001', 'STF-INV-1', 'Invitee', '{"kind":"STAFF","email":"invitee@example.invalid"}'),
  ('13000000-0000-4000-8000-0000000008a2', '10000000-0000-4000-8000-000000000001', 'STF-INV-2', 'Second', '{"kind":"STAFF","email":"second@example.invalid"}'),
  ('13000000-0000-4000-8000-0000000008a3', '10000000-0000-4000-8000-000000000001', 'STF-INV-3', 'NoEmail', '{"kind":"STAFF"}'),
  ('13000000-0000-4000-8000-0000000008a4', '10000000-0000-4000-8000-000000000001', 'STF-INV-4', 'Already', '{"kind":"STAFF","email":"already@example.invalid"}');
insert into identity (tenant_id, person_id, issuer, subject) values
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000008a4', 'dev', 'dev-already-in');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;

-- IV1: the email must be the one on the staff list, the person must not already sign in, one pending at a time, 14 days.
do $$ declare i1 uuid; begin
  begin insert into staff_invitation (tenant_id, person_id, email, invited_by, expires_at) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000008a1', 'someone.else@example.invalid', '13000000-0000-4000-8000-000000000001', now() + interval '14 days');
    raise exception 'IV1 failed: other email'; exception when check_violation then null; end;
  begin insert into staff_invitation (tenant_id, person_id, email, invited_by, expires_at) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000008a3', 'x@example.invalid', '13000000-0000-4000-8000-000000000001', now() + interval '14 days');
    raise exception 'IV1 failed: no email on record'; exception when check_violation then null; end;
  begin insert into staff_invitation (tenant_id, person_id, email, invited_by, expires_at) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000008a1', 'invitee@example.invalid', '13000000-0000-4000-8000-000000000001', now() + interval '60 days');
    raise exception 'IV1 failed: too long'; exception when check_violation then null; end;
  begin insert into staff_invitation (tenant_id, person_id, email, invited_by, invited_at, expires_at) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000008a4', 'already@example.invalid', '13000000-0000-4000-8000-000000000001', now(), now() + interval '14 days');
    raise exception 'IV1 failed: a person who can already sign in'; exception when check_violation then null; end;
  insert into staff_invitation (tenant_id, person_id, email, invited_by, invited_at, expires_at) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000008a1', 'invitee@example.invalid', '13000000-0000-4000-8000-000000000001', now(), now() + interval '14 days') returning id into i1;
  insert into ids values ('i1', i1);
  begin insert into staff_invitation (tenant_id, person_id, email, invited_by, invited_at, expires_at) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000008a1', 'invitee@example.invalid', '13000000-0000-4000-8000-000000000001', now() + interval '1 second', now() + interval '14 days' + interval '1 second');
    raise exception 'IV1 failed: two pending'; exception when unique_violation then null; end;
  raise notice 'IV1 pass';
end $$;

-- IV2: an invitation is withdrawn once, never edited or deleted.
do $$ declare i2 uuid; i1 uuid; begin
  select v into i1 from ids where k = 'i1';
  insert into staff_invitation (tenant_id, person_id, email, invited_by, invited_at, expires_at) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000008a2', 'second@example.invalid', '13000000-0000-4000-8000-000000000001', now(), now() + interval '14 days') returning id into i2;
  begin update staff_invitation set email = 'x@example.invalid' where id = i2; raise exception 'IV2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin update staff_invitation set status = 'REVOKED' where id = i2; raise exception 'IV2 failed: withdrawn without who';
  exception when check_violation then null; end;
  update staff_invitation set status = 'REVOKED', revoked_by = '13000000-0000-4000-8000-000000000001', revoked_at = now() where id = i2;
  begin update staff_invitation set status = 'PENDING', revoked_by = null, revoked_at = null where id = i2; raise exception 'IV2 failed: revived';
  exception when check_violation then null; end;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from staff_invitation) then raise exception 'IV2 failed: other school sees invitations'; end if;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  raise notice 'IV2 pass';
end $$;

-- IV3: the first verified sign-in links to the invited person, once; nothing else links.
do $$ declare i1 uuid; n integer; begin
  select v into i1 from ids where k = 'i1';
  reset role;
  if invitation_claim('https://idp.example', 'sub-1', 'someone.else@example.invalid') <> 0 then raise exception 'IV3 failed: a stranger linked'; end if;
  if invitation_claim('phone', 'sub-1', 'invitee@example.invalid') <> 0 then raise exception 'IV3 failed: a phone sign-in linked'; end if;
  if invitation_claim('https://idp.example', 'sub-1', null) <> 0 then raise exception 'IV3 failed: no email linked'; end if;
  n := invitation_claim('https://idp.example', 'sub-1', 'Invitee@Example.Invalid');
  if n <> 1 then raise exception 'IV3 failed: expected one link, got %', n; end if;
  if not exists (select 1 from identity where person_id = '13000000-0000-4000-8000-0000000008a1' and subject = 'sub-1' and verified_at is not null) then
    raise exception 'IV3 failed: no identity'; end if;
  if (select status from staff_invitation where id = i1) <> 'ACCEPTED' then raise exception 'IV3 failed: not used up'; end if;
  if invitation_claim('https://idp.example', 'sub-2', 'invitee@example.invalid') <> 0 then raise exception 'IV3 failed: used twice'; end if;
  -- An expired or withdrawn invitation links nobody.
  alter table staff_invitation disable trigger staff_invitation_guard;
  insert into staff_invitation (tenant_id, person_id, email, invited_by, invited_at, expires_at) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-0000000008a2', 'second@example.invalid', '13000000-0000-4000-8000-000000000001', now() - interval '20 days', now() - interval '6 days');
  alter table staff_invitation enable trigger staff_invitation_guard;
  if invitation_claim('https://idp.example', 'sub-3', 'second@example.invalid') <> 0 then raise exception 'IV3 failed: expired or withdrawn linked'; end if;
  raise notice 'IV3 pass';
end $$;
rollback;
\echo staff_invitation_test OK
