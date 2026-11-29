-- B76 / M16: half-day leave. A request for one date may be for the first or the second half of the day and then counts
-- as half a day. The two halves of one date can be requested separately (the first by one request, the second by
-- another); anything else that overlaps is still refused. The half is fixed once requested, like the dates.

alter table leave_request add column half_day text check (half_day in ('FIRST','SECOND'));
alter table leave_request add constraint leave_half_day_shape
  check (half_day is null or (from_date = to_date and days = 0.5));

create or replace function hr_guard() returns trigger language plpgsql as $$
declare allowance numeric; used numeric;
begin
  if tg_table_name = 'staff_profile' then
    if tg_op = 'DELETE' then raise exception 'staff records are not deleted' using errcode = 'check_violation'; end if;
    if exists (select 1 from student_enrollment where student_person_id = new.person_id) then
      raise exception 'a student cannot have a staff profile' using errcode = 'check_violation';
    end if;
    new.updated_at := now();
    return new;
  end if;
  -- leave_request
  if tg_op = 'DELETE' then raise exception 'leave requests are permanent' using errcode = 'check_violation'; end if;
  if tg_op = 'INSERT' then
    if exists (select 1 from leave_request l where l.tenant_id = new.tenant_id and l.person_id = new.person_id
                  and l.status in ('PENDING','APPROVED') and l.from_date <= new.to_date and l.to_date >= new.from_date
                  and not (l.half_day is not null and new.half_day is not null and l.half_day <> new.half_day)) then
      raise exception 'overlapping leave' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if (new.person_id, new.leave_type, new.from_date, new.to_date, new.days, new.campus_id, new.academic_year_id, new.half_day)
     is distinct from (old.person_id, old.leave_type, old.from_date, old.to_date, old.days, old.campus_id, old.academic_year_id, old.half_day) then
    raise exception 'a leave request cannot be edited' using errcode = 'check_violation';
  end if;
  if new.status = old.status then return new; end if;
  if old.status <> 'PENDING' then
    raise exception 'a decided request is final' using errcode = 'check_violation';
  end if;
  if new.status = 'APPROVED' then
    if new.decided_by is null or new.decided_by = new.person_id then
      raise exception 'leave must be approved by someone else' using errcode = 'check_violation';
    end if;
    if new.leave_type <> 'UNPAID' then
      perform pg_advisory_xact_lock(hashtext(new.person_id::text || new.academic_year_id::text));
      select coalesce(max(a.days), 0) into allowance from leave_allowance a
       where a.tenant_id = new.tenant_id and a.campus_id = new.campus_id and a.academic_year_id = new.academic_year_id and a.leave_type = new.leave_type;
      select coalesce(sum(l.days), 0) into used from leave_request l
       where l.tenant_id = new.tenant_id and l.person_id = new.person_id and l.academic_year_id = new.academic_year_id
         and l.leave_type = new.leave_type and l.status = 'APPROVED' and l.id <> new.id;
      if used + new.days > allowance then
        raise exception 'insufficient leave balance' using errcode = 'check_violation';
      end if;
    end if;
  end if;
  new.decided_at := now();
  return new;
end $$;
