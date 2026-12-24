-- B188 / M27: an endpoint can be for one campus. It then receives only the events of that campus; an endpoint without a
-- campus receives everything, as before. The campus of an event is worked out from what the event is about (an academic
-- year, an import, a substitution). Events that belong to no campus (published school settings) go only to school-wide endpoints.

alter table webhook_endpoint add column campus_id uuid;
alter table webhook_endpoint add constraint webhook_endpoint_campus_fk foreign key (tenant_id, campus_id) references campus(tenant_id, id);

create function outbox_campus(p_tenant uuid, p_type text, p_id text) returns uuid
  language plpgsql stable security definer set search_path = public as $$
declare c uuid;
begin
  begin
    if p_type = 'academic_year' then
      select y.campus_id into c from academic_year y where y.tenant_id = p_tenant and y.id = p_id::uuid;
    elsif p_type = 'import_batch' then
      select y.campus_id into c from import_batch b join academic_year y on y.tenant_id = b.tenant_id and y.id = b.academic_year_id where b.tenant_id = p_tenant and b.id = p_id::uuid;
    elsif p_type = 'substitution' then
      select y.campus_id into c from substitution s join timetable_entry t on t.tenant_id = s.tenant_id and t.id = s.timetable_entry_id
        join academic_year y on y.tenant_id = t.tenant_id and y.id = t.academic_year_id where s.tenant_id = p_tenant and s.id = p_id::uuid;
    end if;
  exception when invalid_text_representation then c := null;
  end;
  return c;
end $$;
revoke all on function outbox_campus(uuid, text, text) from public;
grant execute on function outbox_campus(uuid, text, text) to schoomano_app;

create or replace function webhook_fan_out(p_limit integer) returns integer
  language plpgsql security definer set search_path = public as $$
declare ev outbox_event%rowtype; n integer := 0; ec uuid;
begin
  for ev in select * from outbox_event where webhooked_at is null order by occurred_at limit p_limit for update skip locked
  loop
    ec := outbox_campus(ev.tenant_id, ev.aggregate_type, ev.aggregate_id);
    insert into webhook_delivery (tenant_id, endpoint_id, outbox_event_id)
    select e.tenant_id, e.id, ev.id from webhook_endpoint e
     where e.tenant_id = ev.tenant_id and e.active and e.created_at <= ev.occurred_at and ev.event_type = any (e.event_types)
       and (e.campus_id is null or e.campus_id = ec)
    on conflict do nothing;
    update outbox_event set webhooked_at = now() where id = ev.id;
    n := n + 1;
  end loop;
  return n;
end $$;

grant select (campus_id) on webhook_endpoint to schoomano_app;
