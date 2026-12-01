-- B104/B105 editing vehicles, routes and stops. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
insert into vehicle (id, tenant_id, campus_id, registration, capacity) values
  ('1c100000-0000-4000-8000-000000000001', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'KA01EDIT1', 3),
  ('1c100000-0000-4000-8000-000000000002', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'KA01EDIT2', 1),
  ('1c100000-0000-4000-8000-000000000003', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000002', 'KA02EDIT3', 5);
insert into transport_route (id, tenant_id, campus_id, name, vehicle_id, driver_name) values
  ('1c100000-0000-4000-8000-000000000011', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Edit route', '1c100000-0000-4000-8000-000000000001', 'Driver Q');
insert into route_stop (id, tenant_id, route_id, sequence, name, pickup_time) values
  ('1c100000-0000-4000-8000-000000000021', '10000000-0000-4000-8000-000000000001', '1c100000-0000-4000-8000-000000000011', 1, 'First stop', '07:00'),
  ('1c100000-0000-4000-8000-000000000022', '10000000-0000-4000-8000-000000000001', '1c100000-0000-4000-8000-000000000011', 2, 'Second stop', '07:10');
insert into student_enrollment (tenant_id, student_person_id, campus_id, academic_year_id) values
  ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000021', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001')
  on conflict do nothing;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- TE1: with two students on the route the vehicle's capacity cannot fall below two; above is fine.
do $$ begin
  insert into transport_assignment (tenant_id, academic_year_id, student_person_id, route_id, stop_id) values
    ('10000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020',
     '1c100000-0000-4000-8000-000000000011', '1c100000-0000-4000-8000-000000000021'),
    ('10000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000021',
     '1c100000-0000-4000-8000-000000000011', '1c100000-0000-4000-8000-000000000021');
  update vehicle set capacity = 2, registration = 'KA01EDIT1B' where id = '1c100000-0000-4000-8000-000000000001';
  begin update vehicle set capacity = 1 where id = '1c100000-0000-4000-8000-000000000001';
    raise exception 'TE1 failed: capacity cut below the students on the route';
  exception when check_violation then null; end;
  raise notice 'TE1 pass: a vehicle cannot be made too small';
end $$;

-- TE2: a vehicle on a running route cannot be retired, and never moves campus; a route cannot move campus either.
do $$ begin
  begin update vehicle set active = false where id = '1c100000-0000-4000-8000-000000000001';
    raise exception 'TE2 failed: vehicle in use retired';
  exception when check_violation then null; end;
  begin update vehicle set campus_id = '12000000-0000-4000-8000-000000000002' where id = '1c100000-0000-4000-8000-000000000002';
    raise exception 'TE2 failed: vehicle moved campus';
  exception when check_violation then null; end;
  begin update transport_route set campus_id = '12000000-0000-4000-8000-000000000002' where id = '1c100000-0000-4000-8000-000000000011';
    raise exception 'TE2 failed: route moved campus';
  exception when check_violation then null; end;
  begin delete from vehicle where id = '1c100000-0000-4000-8000-000000000002';
    raise exception 'TE2 failed: vehicle deleted';
  exception when check_violation or insufficient_privilege then null; end;
  update vehicle set active = false where id = '1c100000-0000-4000-8000-000000000002';
  raise notice 'TE2 pass: vehicles and routes stay put and are retired, not deleted';
end $$;

-- TE3: a route takes only a running vehicle of its own campus, and stops running only once it has no students.
do $$ begin
  begin update transport_route set vehicle_id = '1c100000-0000-4000-8000-000000000002' where id = '1c100000-0000-4000-8000-000000000011';
    raise exception 'TE3 failed: retired vehicle given to a route';
  exception when check_violation then null; end;
  begin update transport_route set vehicle_id = '1c100000-0000-4000-8000-000000000003' where id = '1c100000-0000-4000-8000-000000000011';
    raise exception 'TE3 failed: vehicle of another campus given to a route';
  exception when check_violation then null; end;
  update transport_route set driver_name = 'Driver R', driver_phone = '+919800000001', name = 'Edit route 2' where id = '1c100000-0000-4000-8000-000000000011';
  begin update transport_route set active = false where id = '1c100000-0000-4000-8000-000000000011';
    raise exception 'TE3 failed: route with students stopped';
  exception when check_violation then null; end;
  update transport_assignment set status = 'ENDED', ended_on = current_date where route_id = '1c100000-0000-4000-8000-000000000011';
  update transport_route set active = false where id = '1c100000-0000-4000-8000-000000000011';
  raise notice 'TE3 pass: route edits keep students safe';
end $$;

-- TE4: stops can be renamed and retimed; a stop stays on its route; a stop anyone used cannot be removed, an unused one can.
do $$ begin
  update route_stop set name = 'First stop (gate)', pickup_time = '07:05' where id = '1c100000-0000-4000-8000-000000000021';
  begin update route_stop set route_id = (select id from transport_route where id <> '1c100000-0000-4000-8000-000000000011' limit 1)
     where id = '1c100000-0000-4000-8000-000000000021';
    raise exception 'TE4 failed: stop moved to another route';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from route_stop where id = '1c100000-0000-4000-8000-000000000021';
    raise exception 'TE4 failed: stop that was used was removed';
  exception when check_violation then null; end;
  delete from route_stop where id = '1c100000-0000-4000-8000-000000000022';
  raise notice 'TE4 pass: stops edit, and only unused ones go';
end $$;

-- TE5: a retired route comes back only with a running vehicle; once the vehicle is back, it does.
do $$ begin
  update transport_route set vehicle_id = null where id = '1c100000-0000-4000-8000-000000000011';
  update transport_route set active = true where id = '1c100000-0000-4000-8000-000000000011';
  update transport_route set active = false where id = '1c100000-0000-4000-8000-000000000011';
  update vehicle set active = true where id = '1c100000-0000-4000-8000-000000000001';
  update transport_route set vehicle_id = '1c100000-0000-4000-8000-000000000001' where id = '1c100000-0000-4000-8000-000000000011';
  update transport_route set active = false where id = '1c100000-0000-4000-8000-000000000011';
  update vehicle set active = false where id = '1c100000-0000-4000-8000-000000000001';
  begin update transport_route set active = true where id = '1c100000-0000-4000-8000-000000000011';
    raise exception 'TE5 failed: route restored onto a retired vehicle';
  exception when check_violation then null; end;
  update vehicle set active = true where id = '1c100000-0000-4000-8000-000000000001';
  update transport_route set active = true where id = '1c100000-0000-4000-8000-000000000011';
  raise notice 'TE5 pass: routes come back only with a running vehicle';
end $$;
rollback;
