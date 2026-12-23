-- B149 / M13 a notice to one family. Besides the whole campus, a class or a programme, an office sender can write to the family of one
-- child: the guardians of that child and of every child who shares the child's household (the child alone when there is no household).
-- Applies to sent and scheduled notices; it excludes a class or a programme.
alter table notice add column family_student_id uuid;
alter table notice add foreign key (tenant_id, family_student_id) references person(tenant_id, id);
alter table notice add check (family_student_id is null or (class_section_id is null and programme_id is null));
alter table notice_scheduled add column family_student_id uuid;
alter table notice_scheduled add foreign key (tenant_id, family_student_id) references person(tenant_id, id);
alter table notice_scheduled add check (family_student_id is null or (class_section_id is null and programme_id is null));

-- Guardians to reach for a child's family at a campus: guardians of the child and of the child's household mates who are enrolled there.
create function notice_audience_family(p_tenant uuid, p_campus uuid, p_student uuid)
  returns table (guardian_id uuid, student_id uuid)
  language sql stable security definer set search_path = public as $$
  select distinct on (r.guardian_person_id) r.guardian_person_id, r.student_person_id
    from guardian_relationship r
    join person g on g.id = r.guardian_person_id and g.status = 'ACTIVE'
    join student_enrollment e on e.student_person_id = r.student_person_id and e.status = 'ENROLLED' and e.tenant_id = r.tenant_id
   where r.tenant_id = p_tenant
     and r.status in ('ACTIVE', 'RESTRICTED')
     and r.can_receive_notices
     and r.valid_from <= now() and (r.valid_to is null or r.valid_to > now())
     and e.campus_id = p_campus
     and (r.student_person_id = p_student
          or exists (select 1 from household_member a join household_member b on b.tenant_id = a.tenant_id and b.household_id = a.household_id
                      where a.tenant_id = p_tenant and a.person_id = p_student and a.member_role = 'STUDENT'
                        and b.person_id = r.student_person_id and b.member_role = 'STUDENT'))
   order by r.guardian_person_id, r.student_person_id
$$;
revoke all on function notice_audience_family(uuid, uuid, uuid) from public;
revoke all on function notice_audience_family(uuid, uuid, uuid) from schoomano_app;

create or replace function notice_publish(p_notice uuid) returns integer
  language plpgsql security definer set search_path = public as $$
declare n notice%rowtype; g record; total integer := 0;
begin
  select * into n from notice where id = p_notice;
  if not found or n.tenant_id is distinct from app_current_tenant() then
    raise exception 'notice not found' using errcode = 'check_violation';
  end if;
  if exists (select 1 from notice_delivery where notice_id = n.id) then
    raise exception 'notice already published' using errcode = 'check_violation';
  end if;
  if n.family_student_id is not null then
    for g in select * from notice_audience_family(n.tenant_id, n.campus_id, n.family_student_id) loop
      perform notice_deliver(n.tenant_id, n.id, g.guardian_id, g.student_id);
      total := total + 1;
    end loop;
    return total;
  end if;
  if n.programme_id is not null then
    for g in select * from notice_audience_programme(n.tenant_id, n.campus_id, n.programme_id) loop
      perform notice_deliver(n.tenant_id, n.id, g.guardian_id, g.student_id);
      total := total + 1;
    end loop;
    return total;
  end if;
  for g in select * from notice_audience(n.tenant_id, n.campus_id, n.class_section_id, null, false) loop
    perform notice_deliver(n.tenant_id, n.id, g.guardian_id, g.student_id);
    total := total + 1;
  end loop;
  return total;
end $$;

create or replace function notice_scheduled_guard() returns trigger language plpgsql as $$
begin
  if tg_op = 'INSERT' then
    if new.status <> 'SCHEDULED' or new.attempts <> 0 then
      raise exception 'a scheduled notice starts as scheduled' using errcode = 'check_violation';
    end if;
    if new.send_at < now() + interval '5 minutes' or new.send_at > now() + interval '90 days' then
      raise exception 'send time must be between 5 minutes and 90 days from now' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if (new.tenant_id, new.campus_id, new.class_section_id, new.programme_id, new.family_student_id, new.title, new.body, new.sms_text, new.created_by, new.created_at)
     is distinct from
     (old.tenant_id, old.campus_id, old.class_section_id, old.programme_id, old.family_student_id, old.title, old.body, old.sms_text, old.created_by, old.created_at) then
    raise exception 'a scheduled notice cannot be rewritten' using errcode = 'check_violation';
  end if;
  if new.send_at is distinct from old.send_at then
    if old.status not in ('SCHEDULED', 'FAILED') or new.status is distinct from old.status then
      raise exception 'only a waiting or failed notice can be moved' using errcode = 'check_violation';
    end if;
    if new.send_at < now() + interval '5 minutes' or new.send_at > now() + interval '90 days' then
      raise exception 'send time must be between 5 minutes and 90 days from now' using errcode = 'check_violation';
    end if;
    if old.status = 'FAILED' then
      new.status := 'SCHEDULED'; new.attempts := 0; new.last_error := null;
    end if;
    return new;
  end if;
  if old.status = 'FAILED' then
    if new.status not in ('FAILED', 'CANCELLED') then
      raise exception 'this notice has already been settled' using errcode = 'check_violation';
    end if;
  elsif old.status <> 'SCHEDULED' and new.status is distinct from old.status then
    raise exception 'this notice has already been settled' using errcode = 'check_violation';
  end if;
  return new;
end $$;

create or replace function notice_release_due(p_limit integer) returns integer
  language plpgsql security definer set search_path = public as $$
declare s notice_scheduled%rowtype; nid uuid; done integer := 0;
begin
  for s in select * from notice_scheduled where status = 'SCHEDULED' and send_at <= now()
            order by send_at limit p_limit for update skip locked
  loop
    begin
      perform set_config('app.tenant_id', s.tenant_id::text, true);
      insert into notice (tenant_id, campus_id, class_section_id, programme_id, family_student_id, kind, title, body, sms_text, created_by)
      values (s.tenant_id, s.campus_id, s.class_section_id, s.programme_id, s.family_student_id, 'ANNOUNCEMENT', s.title, s.body, s.sms_text, s.created_by)
      returning id into nid;
      perform notice_publish(nid);
      update notice_scheduled set status = 'SENT', notice_id = nid where id = s.id;
      done := done + 1;
    exception when others then
      update notice_scheduled
         set attempts = attempts + 1, last_error = left(sqlerrm, 300),
             status = case when attempts + 1 >= 3 then 'FAILED' else 'SCHEDULED' end
       where id = s.id;
    end;
  end loop;
  perform set_config('app.tenant_id', '', true);
  return done;
end $$;
