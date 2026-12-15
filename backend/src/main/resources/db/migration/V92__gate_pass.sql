-- B126 / M21 gate passes. The office issues a pass for a child to leave during the school day with a named adult; the gate
-- releases the child once, on that day, against the pass; the guardians are told. A child has at most one open pass a day.
create table gate_pass (
  id                 uuid primary key default gen_random_uuid(),
  tenant_id          uuid not null references tenant(id),
  campus_id          uuid not null,
  student_person_id  uuid not null,
  valid_on           date not null,
  reason             text not null check (char_length(btrim(reason)) between 3 and 200),
  collector_name     text not null check (char_length(btrim(collector_name)) between 2 and 80),
  collector_relation text not null check (char_length(btrim(collector_relation)) between 2 and 40),
  collector_phone    text check (collector_phone is null or char_length(collector_phone) between 5 and 20),
  status             text not null default 'ISSUED' check (status in ('ISSUED','RELEASED','CANCELLED')),
  issued_by          uuid not null,
  issued_at          timestamptz not null default now(),
  released_by        uuid,
  released_at        timestamptz,
  unique (tenant_id, id),
  foreign key (tenant_id, campus_id) references campus(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, issued_by) references person(tenant_id, id),
  foreign key (tenant_id, released_by) references person(tenant_id, id),
  check ((status = 'RELEASED') = (released_at is not null))
);
create unique index gate_pass_one_open on gate_pass (tenant_id, student_person_id, valid_on) where status = 'ISSUED';
create index gate_pass_by_day on gate_pass (tenant_id, campus_id, valid_on);
alter table gate_pass enable row level security;
alter table gate_pass force row level security;
create policy tenant_isolation on gate_pass using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (status, released_by, released_at) on gate_pass to schoomano_app;

create function gate_pass_guard() returns trigger language plpgsql as $$
declare today date := (now() at time zone 'Asia/Kolkata')::date;
begin
  if tg_op = 'DELETE' then raise exception 'gate passes are kept' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if new.status <> 'ISSUED' or new.released_by is not null then raise exception 'a pass starts open' using errcode = 'check_violation'; end if;
    if new.valid_on < today or new.valid_on > today + 7 then raise exception 'a pass is for today or the next week' using errcode = 'check_violation'; end if;
    if not exists (select 1 from student_enrollment e where e.tenant_id = new.tenant_id and e.student_person_id = new.student_person_id
                     and e.campus_id = new.campus_id and e.status = 'ENROLLED') then
      raise exception 'the child is not enrolled at this campus' using errcode = 'check_violation'; end if;
    return new;
  end if;
  if (new.campus_id, new.student_person_id, new.valid_on, new.reason, new.collector_name, new.collector_relation, new.collector_phone, new.issued_by, new.issued_at)
     is distinct from (old.campus_id, old.student_person_id, old.valid_on, old.reason, old.collector_name, old.collector_relation, old.collector_phone, old.issued_by, old.issued_at) then
    raise exception 'a pass cannot be edited, cancel it and issue a new one' using errcode = 'check_violation';
  end if;
  if new.status <> old.status then
    if old.status <> 'ISSUED' then raise exception 'a used or cancelled pass stays as it is' using errcode = 'check_violation'; end if;
    if new.status = 'RELEASED' then
      if old.valid_on <> today then raise exception 'a pass works only on its day' using errcode = 'check_violation'; end if;
      if new.released_by is null then raise exception 'say who released the child' using errcode = 'check_violation'; end if;
    elsif new.released_by is not null or new.released_at is not null then
      raise exception 'only a release records who let the child go' using errcode = 'check_violation';
    end if;
  elsif (new.released_by, new.released_at) is distinct from (old.released_by, old.released_at) then
    raise exception 'a release is recorded once' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger gate_pass_guard before insert or update or delete on gate_pass for each row execute function gate_pass_guard();

-- Tells the guardians that the child has left with the named adult.
create function gate_pass_notify(p_pass uuid) returns integer
  language plpgsql security definer set search_path = public as $$
declare t uuid := app_current_tenant(); gp gate_pass%rowtype; stu person%rowtype; nid uuid; g record; total integer := 0;
begin
  if t is null then raise exception 'no school selected' using errcode = 'check_violation'; end if;
  select * into gp from gate_pass where id = p_pass and tenant_id = t;
  if not found or gp.status <> 'RELEASED' then raise exception 'pass not released' using errcode = 'check_violation'; end if;
  select * into stu from person where id = gp.student_person_id and tenant_id = t;
  if not exists (select 1 from notice_audience(t, null, null, stu.id, false)) then return 0; end if;
  insert into notice (tenant_id, campus_id, kind, title, body, sms_text, created_by)
  values (t, gp.campus_id, 'ATTENDANCE', stu.given_name || ' has left school',
          stu.given_name || ' left school at ' || to_char(gp.released_at at time zone 'Asia/Kolkata', 'HH12:MI AM') || ' with ' || gp.collector_name
            || ' (' || gp.collector_relation || '). Reason: ' || gp.reason || '.',
          'Schoomano: a message about your child is waiting for you in the app.', gp.released_by)
  returning id into nid;
  for g in select * from notice_audience(t, null, null, stu.id, false) loop
    perform notice_deliver(t, nid, g.guardian_id, g.student_id);
    total := total + 1;
  end loop;
  return total;
end $$;
revoke all on function gate_pass_notify(uuid) from public;
grant execute on function gate_pass_notify(uuid) to schoomano_app;
