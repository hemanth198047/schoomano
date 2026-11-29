-- B77 boarding notices. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into vehicle (id, tenant_id, campus_id, registration, capacity) values
  ('1d000000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'KA01TN1', 10);
insert into transport_route (id, tenant_id, campus_id, name, vehicle_id, driver_name) values
  ('1d000000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Route TN', '1d000000-0000-4000-8000-000000000001', 'Driver N');
insert into route_stop (id, tenant_id, route_id, sequence, name, pickup_time) values
  ('1d000000-0000-4000-8000-000000000003', '10000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-000000000002', 1, 'Stop N', '07:10');
insert into transport_assignment (tenant_id, academic_year_id, student_person_id, route_id, stop_id) values
  ('10000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020',
   '1d000000-0000-4000-8000-000000000002', '1d000000-0000-4000-8000-000000000003');
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- TN1: boarding tells every guardian who may receive notices, in the app only, once.
do $$ declare ev uuid; k int; begin
  insert into boarding_event (tenant_id, route_id, student_person_id, trip_date, trip, event, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-000000000002', '13000000-0000-4000-8000-000000000020',
     (now() at time zone 'Asia/Kolkata')::date, 'MORNING', 'BOARDED', '13000000-0000-4000-8000-000000000002');
  insert into outbox_event (tenant_id, aggregate_type, aggregate_id, event_type, payload)
  values ('10000000-0000-4000-8000-000000000001', 'student', '13000000-0000-4000-8000-000000000020', 'transport.boarded',
          jsonb_build_object('routeId', '1d000000-0000-4000-8000-000000000002', 'trip', 'MORNING',
                             'tripDate', (now() at time zone 'Asia/Kolkata')::date::text)) returning id into ev;
  perform notice_process_outbox(50);
  if (select published_at from outbox_event where id = ev) is null then raise exception 'TN1 failed: event not consumed'; end if;
  select count(*) into k from notice where source_event = ev and kind = 'TRANSPORT' and body like '%got on the bus (morning trip) at %';
  if k <> 1 then raise exception 'TN1 failed: expected one boarding notice, got %', k; end if;
  if (select count(*) from notice_delivery d join notice n on n.id = d.notice_id where n.source_event = ev and d.channel = 'IN_APP') <> 2 then
    raise exception 'TN1 failed: both guardians should be told';
  end if;
  if (select count(*) from notice_delivery d join notice n on n.id = d.notice_id where n.source_event = ev and d.channel = 'SMS') <> 0 then
    raise exception 'TN1 failed: a text message was queued';
  end if;
  update outbox_event set published_at = null where id = ev;
  perform notice_process_outbox(50);
  if (select count(*) from notice where source_event = ev) <> 1 then raise exception 'TN1 failed: duplicate on reprocess'; end if;
  raise notice 'TN1 pass: boarding notices are in-app only and once';
end $$;

-- TN2: getting off says so, and a guardian whose notices are off is not told.
reset role;
update guardian_relationship set can_receive_notices = false where guardian_person_id = '13000000-0000-4000-8000-000000000011';
set local role schoomano_app;
do $$ declare ev uuid; begin
  insert into boarding_event (tenant_id, route_id, student_person_id, trip_date, trip, event, recorded_by) values
    ('10000000-0000-4000-8000-000000000001', '1d000000-0000-4000-8000-000000000002', '13000000-0000-4000-8000-000000000020',
     (now() at time zone 'Asia/Kolkata')::date, 'MORNING', 'ALIGHTED', '13000000-0000-4000-8000-000000000002');
  insert into outbox_event (tenant_id, aggregate_type, aggregate_id, event_type, payload)
  values ('10000000-0000-4000-8000-000000000001', 'student', '13000000-0000-4000-8000-000000000020', 'transport.alighted',
          jsonb_build_object('routeId', '1d000000-0000-4000-8000-000000000002', 'trip', 'MORNING',
                             'tripDate', (now() at time zone 'Asia/Kolkata')::date::text)) returning id into ev;
  perform notice_process_outbox(50);
  if (select count(*) from notice where source_event = ev and title = 'Got off the bus' and body like '%got off the bus%') <> 1 then
    raise exception 'TN2 failed: no notice for getting off';
  end if;
  if (select count(*) from notice_delivery d join notice n on n.id = d.notice_id where n.source_event = ev) <> 1
     or (select recipient_person_id from notice_delivery d join notice n on n.id = d.notice_id where n.source_event = ev)
        <> '13000000-0000-4000-8000-000000000010' then
    raise exception 'TN2 failed: only the guardian with notices on should be told';
  end if;
  raise notice 'TN2 pass: alighting notice reaches only guardians who receive notices';
end $$;
rollback;
