-- B154 parent notice preferences (M13). A parent may choose not to get text messages for ordinary school announcements.
-- The in-app notice is always delivered. Attendance and substitution alerts, and every safety, security, visitor and
-- approval message, ignore this choice. With no row, text messages go out as before.
create table notice_preference (
  tenant_id  uuid not null references tenant(id),
  person_id  uuid not null,
  sms_announcements boolean not null default true,
  updated_at timestamptz not null default now(),
  primary key (tenant_id, person_id),
  foreign key (tenant_id, person_id) references person(tenant_id, id)
);
alter table notice_preference enable row level security;
alter table notice_preference force row level security;
create policy tenant_isolation on notice_preference using (tenant_id = app_current_tenant()) with check (tenant_id = app_current_tenant());
grant select, insert, update (sms_announcements, updated_at) on notice_preference to schoomano_app;

create or replace function notice_deliver(p_tenant uuid, p_notice uuid, p_person uuid, p_student uuid)
  returns void language plpgsql security definer set search_path = public as $$
declare phone text; opted_out boolean;
begin
  insert into notice_delivery (tenant_id, notice_id, recipient_person_id, student_person_id, channel, status, sent_at)
  values (p_tenant, p_notice, p_person, p_student, 'IN_APP', 'SENT', now())
  on conflict do nothing;
  select mobile_e164 into phone from person where id = p_person;
  select exists (select 1 from notice_preference f join notice n on n.id = p_notice
                  where f.tenant_id = p_tenant and f.person_id = p_person and not f.sms_announcements and n.kind = 'ANNOUNCEMENT')
    into opted_out;
  if phone is null then
    insert into notice_delivery (tenant_id, notice_id, recipient_person_id, student_person_id, channel, status, skipped_reason)
    values (p_tenant, p_notice, p_person, p_student, 'SMS', 'SKIPPED', 'no mobile number')
    on conflict do nothing;
  elsif opted_out then
    insert into notice_delivery (tenant_id, notice_id, recipient_person_id, student_person_id, channel, status, skipped_reason)
    values (p_tenant, p_notice, p_person, p_student, 'SMS', 'SKIPPED', 'parent chose no text messages for announcements')
    on conflict do nothing;
  else
    insert into notice_delivery (tenant_id, notice_id, recipient_person_id, student_person_id, channel, send_after)
    values (p_tenant, p_notice, p_person, p_student, 'SMS', notice_next_sms_time_for(p_tenant, now()))
    on conflict do nothing;
  end if;
end $$;
