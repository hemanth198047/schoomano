-- B169 / M02 waitlist order and priority. An applicant can carry a priority (a sibling already at the school, or a staff member's
-- child) with a reason, and an applied application can be put on the waitlist. The waitlist for a grade is ordered by priority,
-- then by the time the application joined it. Leaving the APPLIED stage takes the application off the waitlist.
alter table admission_application
  add column priority      text not null default 'NORMAL' check (priority in ('NORMAL','SIBLING','STAFF_WARD')),
  add column priority_note text check (priority_note is null or char_length(btrim(priority_note)) between 5 and 300),
  add column waitlisted_at timestamptz,
  add check ((priority = 'NORMAL') = (priority_note is null));
grant update (priority, priority_note, waitlisted_at) on admission_application to schoomano_app;
create index admission_waitlist_order on admission_application (tenant_id, academic_year_id, grade_level_id, waitlisted_at) where waitlisted_at is not null;

create or replace function admission_guard() returns trigger language plpgsql as $$
declare ok boolean;
begin
  if tg_op = 'UPDATE' then
    if (new.campus_id, new.academic_year_id, new.created_by, new.created_at)
       is distinct from (old.campus_id, old.academic_year_id, old.created_by, old.created_at) then
      raise exception 'campus, year and creator of an application cannot change' using errcode = 'check_violation';
    end if;
    if new.status is distinct from old.status then
      ok := (old.status, new.status) in (
        ('ENQUIRY','APPLIED'), ('ENQUIRY','WITHDRAWN'), ('ENQUIRY','REJECTED'),
        ('APPLIED','OFFERED'), ('APPLIED','WITHDRAWN'), ('APPLIED','REJECTED'),
        ('OFFERED','ACCEPTED'), ('OFFERED','DECLINED'), ('OFFERED','WITHDRAWN'),
        ('ACCEPTED','ENROLLED'), ('ACCEPTED','WITHDRAWN'));
      if not ok then
        raise exception 'an application cannot move from % to %', old.status, new.status using errcode = 'check_violation';
      end if;
      new.waitlisted_at := null;
    elsif old.status in ('ENROLLED','DECLINED','WITHDRAWN','REJECTED') then
      raise exception 'a % application is closed', old.status using errcode = 'check_violation';
    end if;
    if new.waitlisted_at is not null and new.status <> 'APPLIED' then
      raise exception 'only an applied application can be on the waitlist' using errcode = 'check_violation';
    end if;
    new.updated_at := now();
  end if;
  return new;
end $$;
