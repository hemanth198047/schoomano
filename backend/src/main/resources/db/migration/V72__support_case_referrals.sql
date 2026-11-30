-- B99 referrals from a support case (M10, item 19): the principal or office refers the child on, to a school counsellor or to an outside agency.
--  * A referral is written once and never edited or deleted. It has a reason of 10 to 1000 characters.
--  * A counsellor referral names a person who currently holds the counsellor role; an agency referral names the agency (2 to 120 characters).
--  * It starts OPEN and ends once, as COMPLETED (an outcome note is optional) or WITHDRAWN (a note of at least 5 characters says why).
--  * A closed case takes no new referrals. A referral that was open when the case closed can still be ended, because the outcome may arrive later.
--  * A case has at most 5 open referrals.

create table support_case_referral (
  id                    uuid primary key default gen_random_uuid(),
  tenant_id             uuid not null references tenant(id),
  case_id               uuid not null,
  kind                  text not null check (kind in ('COUNSELLOR','EXTERNAL')),
  counsellor_person_id  uuid,
  agency                text check (agency is null or char_length(btrim(agency)) between 2 and 120),
  reason                text not null check (char_length(btrim(reason)) between 10 and 1000),
  status                text not null default 'OPEN' check (status in ('OPEN','COMPLETED','WITHDRAWN')),
  outcome_note          text check (outcome_note is null or char_length(outcome_note) <= 500),
  created_by            uuid not null,
  created_at            timestamptz not null default clock_timestamp(),
  concluded_by          uuid,
  concluded_at          timestamptz,
  check ((kind = 'COUNSELLOR') = (counsellor_person_id is not null)),
  check ((kind = 'EXTERNAL') = (agency is not null)),
  check ((status = 'OPEN') = (concluded_at is null)),
  check ((concluded_at is null) = (concluded_by is null)),
  check (status <> 'WITHDRAWN' or char_length(coalesce(btrim(outcome_note), '')) >= 5),
  unique (tenant_id, id),
  foreign key (tenant_id, case_id) references student_support_case(tenant_id, id),
  foreign key (tenant_id, counsellor_person_id) references person(tenant_id, id),
  foreign key (tenant_id, created_by) references person(tenant_id, id),
  foreign key (tenant_id, concluded_by) references person(tenant_id, id)
);
create index support_referral_by_case on support_case_referral (tenant_id, case_id, created_at);
create index support_referral_by_counsellor on support_case_referral (tenant_id, counsellor_person_id, status);

create function support_case_referral_guard() returns trigger language plpgsql as $$
declare c record;
begin
  if tg_op = 'DELETE' then
    raise exception 'referrals are permanent' using errcode = 'check_violation';
  end if;
  if tg_op = 'INSERT' then
    select status into c from student_support_case where tenant_id = new.tenant_id and id = new.case_id;
    if c.status = 'CLOSED' then
      raise exception 'a closed case takes no new referrals' using errcode = 'check_violation';
    end if;
    if new.status <> 'OPEN' then
      raise exception 'a referral starts open' using errcode = 'check_violation';
    end if;
    if new.kind = 'COUNSELLOR' and not exists (
         select 1 from role_grant g
          where g.tenant_id = new.tenant_id and g.person_id = new.counsellor_person_id and g.role_key = 'counsellor'
            and g.valid_from <= now() and (g.valid_to is null or g.valid_to > now())) then
      raise exception 'the person referred to is not a counsellor' using errcode = 'check_violation';
    end if;
    if (select count(*) from support_case_referral r where r.case_id = new.case_id and r.status = 'OPEN') >= 5 then
      raise exception 'a case has at most 5 open referrals' using errcode = 'check_violation';
    end if;
  else
    if (new.case_id, new.kind, new.counsellor_person_id, new.agency, new.reason, new.created_by, new.created_at)
       is distinct from (old.case_id, old.kind, old.counsellor_person_id, old.agency, old.reason, old.created_by, old.created_at) then
      raise exception 'a referral cannot be edited' using errcode = 'check_violation';
    end if;
    if old.status <> 'OPEN' then
      raise exception 'a referral ends only once' using errcode = 'check_violation';
    end if;
  end if;
  return new;
end $$;
create trigger support_case_referral_check before insert or update or delete on support_case_referral
  for each row execute function support_case_referral_guard();

alter table support_case_referral enable row level security;
alter table support_case_referral force row level security;
create policy tenant_isolation on support_case_referral using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert on support_case_referral to schoomano_app;
grant update (status, outcome_note, concluded_by, concluded_at) on support_case_referral to schoomano_app;
