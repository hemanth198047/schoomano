-- B183 / M18: parent consent for activities. An activity can ask for it when it is created. A guardian with the consent
-- right gives or declines for their own child (every answer is kept, the latest counts), and a child cannot be added to such an
-- activity, from the waiting list or by hand, unless the latest answer is "given".

alter table activity add column requires_consent boolean not null default false;

create table activity_consent (
  id                 uuid primary key default gen_random_uuid(),
  tenant_id          uuid not null references tenant(id),
  activity_id        uuid not null,
  student_person_id  uuid not null,
  guardian_person_id uuid not null,
  decision           text not null check (decision in ('GIVEN', 'DECLINED')),
  note               text check (note is null or char_length(note) <= 300),
  decided_at         timestamptz not null default clock_timestamp(),
  unique (tenant_id, id),
  foreign key (tenant_id, activity_id) references activity(tenant_id, id),
  foreign key (tenant_id, student_person_id) references person(tenant_id, id),
  foreign key (tenant_id, guardian_person_id) references person(tenant_id, id)
);
create index activity_consent_latest_idx on activity_consent (tenant_id, activity_id, student_person_id, decided_at desc);

create function activity_consent_guard() returns trigger language plpgsql as $$
declare a activity%rowtype;
begin
  if tg_op <> 'INSERT' then raise exception 'consent answers are kept' using errcode = 'check_violation'; end if;
  select * into a from activity where tenant_id = new.tenant_id and id = new.activity_id;
  if not a.requires_consent then raise exception 'this activity does not ask for consent' using errcode = 'check_violation'; end if;
  if a.status <> 'OPEN' then raise exception 'activity closed' using errcode = 'check_violation'; end if;
  return new;
end $$;
create trigger activity_consent_check before insert or update or delete on activity_consent for each row execute function activity_consent_guard();

create function activity_member_consent_guard() returns trigger language plpgsql as $$
begin
  if (select requires_consent from activity where tenant_id = new.tenant_id and id = new.activity_id)
     and coalesce((select c.decision from activity_consent c where c.tenant_id = new.tenant_id and c.activity_id = new.activity_id
                    and c.student_person_id = new.student_person_id order by c.decided_at desc, c.id desc limit 1), 'NONE') <> 'GIVEN' then
    raise exception 'consent needed from a guardian' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger activity_member_consent_check before insert on activity_member for each row execute function activity_member_consent_guard();

alter table activity_consent enable row level security;
alter table activity_consent force row level security;
create policy tenant_isolation on activity_consent using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on activity_consent to schoomano_app;
