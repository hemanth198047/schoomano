-- B102 the counsellor answers a referral, and is told about it (M10, item 19).
--  * A counsellor referral starts OPEN. The counsellor it names can ACCEPT it (it stays active) or DECLINE it (final, with a note of at least 5 characters).
--  * An accepted referral is then ended as before, COMPLETED or WITHDRAWN. Only an OPEN counsellor referral can be accepted or declined, and only by the counsellor named.
--  * Who accepted and when is kept and never changes. "Open" for the 5-a-case limit now means not yet ended (OPEN or ACCEPTED).
--  * A new SUPPORT kind of staff notice tells the counsellor of a referral, and the person who made it of the answer. Notices never name the child.

alter table support_case_referral add column accepted_by uuid;
alter table support_case_referral add column accepted_at timestamptz;
alter table support_case_referral add foreign key (tenant_id, accepted_by) references person(tenant_id, id);

alter table support_case_referral drop constraint support_case_referral_status_check;
alter table support_case_referral add constraint support_case_referral_status_check
  check (status in ('OPEN','ACCEPTED','COMPLETED','WITHDRAWN','DECLINED'));
alter table support_case_referral drop constraint support_case_referral_check2;
alter table support_case_referral add constraint support_case_referral_active_check
  check ((status in ('OPEN','ACCEPTED')) = (concluded_at is null));
alter table support_case_referral drop constraint support_case_referral_check4;
alter table support_case_referral add constraint support_case_referral_note_check
  check (status not in ('WITHDRAWN','DECLINED') or char_length(coalesce(btrim(outcome_note), '')) >= 5);
alter table support_case_referral add constraint support_case_referral_accepted_check
  check ((accepted_at is null) = (accepted_by is null) and (status <> 'ACCEPTED' or accepted_at is not null) and (status <> 'OPEN' or accepted_at is null));

create or replace function support_case_referral_guard() returns trigger language plpgsql as $$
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
    if (select count(*) from support_case_referral r where r.case_id = new.case_id and r.concluded_at is null) >= 5 then
      raise exception 'a case has at most 5 open referrals' using errcode = 'check_violation';
    end if;
  else
    if (new.case_id, new.kind, new.counsellor_person_id, new.agency, new.reason, new.created_by, new.created_at)
       is distinct from (old.case_id, old.kind, old.counsellor_person_id, old.agency, old.reason, old.created_by, old.created_at) then
      raise exception 'a referral cannot be edited' using errcode = 'check_violation';
    end if;
    if old.concluded_at is not null then
      raise exception 'a referral ends only once' using errcode = 'check_violation';
    end if;
    if old.accepted_at is not null and (new.accepted_at, new.accepted_by) is distinct from (old.accepted_at, old.accepted_by) then
      raise exception 'who accepted a referral cannot change' using errcode = 'check_violation';
    end if;
    if new.status = 'OPEN' and old.status <> 'OPEN' then
      raise exception 'a referral cannot be reopened' using errcode = 'check_violation';
    end if;
    if new.status = 'ACCEPTED' and old.status = 'OPEN' then
      if new.kind <> 'COUNSELLOR' or new.accepted_by is distinct from new.counsellor_person_id then
        raise exception 'only the counsellor named can accept a referral' using errcode = 'check_violation';
      end if;
    end if;
    if new.status = 'DECLINED' and (old.status <> 'OPEN' or new.kind <> 'COUNSELLOR' or new.concluded_by is distinct from new.counsellor_person_id) then
      raise exception 'only the counsellor named can decline, and only before accepting' using errcode = 'check_violation';
    end if;
  end if;
  return new;
end $$;

grant update (status, outcome_note, concluded_by, concluded_at, accepted_by, accepted_at) on support_case_referral to schoomano_app;

alter table notice drop constraint notice_kind_check;
alter table notice add constraint notice_kind_check
  check (kind in ('ANNOUNCEMENT','ATTENDANCE','SUBSTITUTION','APPROVAL','VISITOR','SECURITY','OPERATIONS','HEALTH','TRANSPORT','SUPPORT'));

create or replace function notice_tell_staff(p_kind text, p_campus uuid, p_title text, p_body text, p_recipients uuid[], p_created_by uuid)
  returns integer language plpgsql security definer set search_path = public as $$
declare n uuid; r uuid; total integer := 0; t uuid := app_current_tenant(); people uuid[];
begin
  if t is null then raise exception 'no school selected' using errcode = 'check_violation'; end if;
  if p_kind not in ('APPROVAL','VISITOR','SECURITY','OPERATIONS','SUPPORT') then raise exception 'not a staff notice kind' using errcode = 'check_violation'; end if;
  if p_recipients is null or cardinality(p_recipients) = 0
     or not exists (select 1 from campus where tenant_id = t and id = p_campus) then
    return 0;
  end if;
  select array_agg(id) into people from person where tenant_id = t and status = 'ACTIVE' and id = any (p_recipients);
  if people is null then return 0; end if;
  insert into notice (tenant_id, campus_id, kind, title, body, sms_text, created_by)
    values (t, p_campus, p_kind, left(p_title, 120), left(p_body, 2000), left(p_title, 160), p_created_by) returning id into n;
  foreach r in array people loop
    insert into notice_delivery (tenant_id, notice_id, recipient_person_id, channel, status, sent_at)
      values (t, n, r, 'IN_APP', 'SENT', now()) on conflict do nothing;
    insert into notice_delivery (tenant_id, notice_id, recipient_person_id, channel, status, skipped_reason)
      values (t, n, r, 'SMS', 'SKIPPED', 'staff notices are in-app only') on conflict do nothing;
    total := total + 1;
  end loop;
  return total;
end $$;
