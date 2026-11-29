-- B69 quiet hours as a school setting (M13). Until now no SMS went out between 21:00 and 07:00. A school group may now
-- choose its own window (it may cross midnight). With nothing set, 21:00 to 07:00 India time still applies.
create table notice_quiet_hours (
  tenant_id  uuid primary key references tenant(id),
  quiet_from time not null,
  quiet_to   time not null,
  set_by     uuid not null,
  set_at     timestamptz not null default now(),
  check (quiet_from <> quiet_to),
  foreign key (tenant_id, set_by) references person(tenant_id, id)
);
alter table notice_quiet_hours enable row level security;
alter table notice_quiet_hours force row level security;
create policy tenant_isolation on notice_quiet_hours using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update on notice_quiet_hours to schoomano_app;

-- The next moment SMS may go out. The window runs from p_from to p_to (India time) and may cross midnight.
create function notice_next_sms_time(p timestamptz, p_from time, p_to time) returns timestamptz language sql stable as $$
  select case
    when p_from < p_to and t >= p_from and t < p_to then (d + p_to) at time zone 'Asia/Kolkata'
    when p_from > p_to and t >= p_from then ((d + 1) + p_to) at time zone 'Asia/Kolkata'
    when p_from > p_to and t < p_to then (d + p_to) at time zone 'Asia/Kolkata'
    else p end
  from (select (p at time zone 'Asia/Kolkata')::time as t, (p at time zone 'Asia/Kolkata')::date as d) x
$$;

-- The same, using the school group's own window (or 21:00 to 07:00 when it has set none). Internal.
create function notice_next_sms_time_for(p_tenant uuid, p timestamptz) returns timestamptz
  language sql stable security definer set search_path = public as $$
  select notice_next_sms_time(p, coalesce(q.quiet_from, time '21:00'), coalesce(q.quiet_to, time '07:00'))
    from (select 1) one left join notice_quiet_hours q on q.tenant_id = p_tenant
$$;
revoke all on function notice_next_sms_time_for(uuid, timestamptz) from public;
revoke all on function notice_next_sms_time_for(uuid, timestamptz) from schoomano_app;

create or replace function notice_deliver(p_tenant uuid, p_notice uuid, p_person uuid, p_student uuid)
  returns void language plpgsql security definer set search_path = public as $$
declare phone text;
begin
  insert into notice_delivery (tenant_id, notice_id, recipient_person_id, student_person_id, channel, status, sent_at)
  values (p_tenant, p_notice, p_person, p_student, 'IN_APP', 'SENT', now())
  on conflict do nothing;
  select mobile_e164 into phone from person where id = p_person;
  if phone is null then
    insert into notice_delivery (tenant_id, notice_id, recipient_person_id, student_person_id, channel, status, skipped_reason)
    values (p_tenant, p_notice, p_person, p_student, 'SMS', 'SKIPPED', 'no mobile number')
    on conflict do nothing;
  else
    insert into notice_delivery (tenant_id, notice_id, recipient_person_id, student_person_id, channel, send_after)
    values (p_tenant, p_notice, p_person, p_student, 'SMS', notice_next_sms_time_for(p_tenant, now()))
    on conflict do nothing;
  end if;
end $$;

create or replace function notice_claim_due_sms(p_limit integer)
  returns table (delivery_id uuid, phone text, text_body text)
  language plpgsql security definer set search_path = public as $$
begin
  return query
  with due as (
    select d.id from notice_delivery d
     where d.channel = 'SMS' and d.status = 'PENDING' and d.send_after <= now()
     order by d.send_after limit p_limit for update skip locked
  ), leased as (
    update notice_delivery d set attempts = d.attempts + 1,
           send_after = notice_next_sms_time_for(d.tenant_id, now() + interval '2 minutes')
      from due where d.id = due.id returning d.id, d.recipient_person_id, d.notice_id
  )
  select l.id, p.mobile_e164, n.sms_text from leased l
    join person p on p.id = l.recipient_person_id
    join notice n on n.id = l.notice_id
   where p.mobile_e164 is not null;
end $$;

create or replace function notice_mark_sms(p_delivery uuid, p_ok boolean, p_error text) returns void
  language plpgsql security definer set search_path = public as $$
begin
  if p_ok then
    update notice_delivery set status = 'SENT', sent_at = now(), last_error = null where id = p_delivery and channel = 'SMS';
  else
    update notice_delivery
       set last_error = left(coalesce(p_error, 'send failed'), 300),
           status = case when attempts >= 3 then 'FAILED' else 'PENDING' end,
           send_after = notice_next_sms_time_for(tenant_id, now() + (attempts * interval '5 minutes'))
     where id = p_delivery and channel = 'SMS';
  end if;
end $$;
