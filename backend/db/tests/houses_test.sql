-- B127 houses and house points. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
insert into house (id, tenant_id, campus_id, name, colour) values
  ('1a000000-0000-4000-8000-0000000000a1', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Ruby', '#CC0000'),
  ('1a000000-0000-4000-8000-0000000000a2', '10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Sapphire', null);

-- HS1: names are unique per campus ignoring case; a colour is a hex code.
do $$ begin
  begin insert into house (tenant_id, campus_id, name) values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'ruby');
    raise exception 'HS1 failed: duplicate name'; exception when unique_violation then null; end;
  begin insert into house (tenant_id, campus_id, name, colour) values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Topaz', 'red');
    raise exception 'HS1 failed: bad colour'; exception when check_violation then null; end;
  raise notice 'HS1 pass';
end $$;

-- HS2: a child joins one house of their own campus; moving is allowed; a child of another campus or a non-student is refused.
do $$ begin
  insert into house_member (tenant_id, student_person_id, house_id, assigned_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', '1a000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000002');
  begin insert into house_member (tenant_id, student_person_id, house_id, assigned_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', '1a000000-0000-4000-8000-0000000000a2', '13000000-0000-4000-8000-000000000002');
    raise exception 'HS2 failed: two houses'; exception when unique_violation then null; end;
  update house_member set house_id = '1a000000-0000-4000-8000-0000000000a2' where student_person_id = '13000000-0000-4000-8000-000000000020';
  begin insert into house_member (tenant_id, student_person_id, house_id, assigned_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000021', '1a000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000002');
    raise exception 'HS2 failed: child of another campus'; exception when check_violation then null; end;
  begin insert into house_member (tenant_id, student_person_id, house_id, assigned_by) values
    ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000002', '1a000000-0000-4000-8000-0000000000a1', '13000000-0000-4000-8000-000000000002');
    raise exception 'HS2 failed: a non-student'; exception when check_violation then null; end;
  raise notice 'HS2 pass';
end $$;

-- HS3: points go to the child's own house, in a year of the same campus, with a reason; never edited or removed.
do $$ declare pid uuid; begin
  insert into house_point (tenant_id, house_id, academic_year_id, student_person_id, points, reason, awarded_by) values
    ('10000000-0000-4000-8000-000000000001', '1a000000-0000-4000-8000-0000000000a2', '15000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 10, 'Won the quiz', '13000000-0000-4000-8000-000000000002') returning id into pid;
  insert into house_point (tenant_id, house_id, academic_year_id, points, reason, awarded_by) values
    ('10000000-0000-4000-8000-000000000001', '1a000000-0000-4000-8000-0000000000a1', '15000000-0000-4000-8000-000000000001', -5, 'Late to assembly', '13000000-0000-4000-8000-000000000002');
  begin insert into house_point (tenant_id, house_id, academic_year_id, student_person_id, points, reason, awarded_by) values
    ('10000000-0000-4000-8000-000000000001', '1a000000-0000-4000-8000-0000000000a1', '15000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 5, 'Wrong house', '13000000-0000-4000-8000-000000000002');
    raise exception 'HS3 failed: points to the wrong house'; exception when check_violation then null; end;
  begin insert into house_point (tenant_id, house_id, academic_year_id, points, reason, awarded_by) values
    ('10000000-0000-4000-8000-000000000001', '1a000000-0000-4000-8000-0000000000a1', '15000000-0000-4000-8000-000000000002', 5, 'Other campus year', '13000000-0000-4000-8000-000000000002');
    raise exception 'HS3 failed: year of another campus'; exception when check_violation then null; end;
  begin insert into house_point (tenant_id, house_id, academic_year_id, points, reason, awarded_by) values
    ('10000000-0000-4000-8000-000000000001', '1a000000-0000-4000-8000-0000000000a1', '15000000-0000-4000-8000-000000000001', 0, 'Nothing', '13000000-0000-4000-8000-000000000002');
    raise exception 'HS3 failed: zero points'; exception when check_violation then null; end;
  begin insert into house_point (tenant_id, house_id, academic_year_id, points, reason, awarded_by) values
    ('10000000-0000-4000-8000-000000000001', '1a000000-0000-4000-8000-0000000000a1', '15000000-0000-4000-8000-000000000001', 101, 'Too many', '13000000-0000-4000-8000-000000000002');
    raise exception 'HS3 failed: huge award'; exception when check_violation then null; end;
  reset role;
  begin update house_point set points = 50 where id = pid; raise exception 'HS3 failed: points edited'; exception when check_violation then null; end;
  begin delete from house_point where id = pid; raise exception 'HS3 failed: points deleted'; exception when check_violation then null; end;
  set local role schoomano_app;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
  raise notice 'HS3 pass';
end $$;

-- HS4: a retired house takes no children and no points, and cannot be brought back.
do $$ begin
  update house set status = 'RETIRED' where id = '1a000000-0000-4000-8000-0000000000a1';
  begin insert into house_point (tenant_id, house_id, academic_year_id, points, reason, awarded_by) values
    ('10000000-0000-4000-8000-000000000001', '1a000000-0000-4000-8000-0000000000a1', '15000000-0000-4000-8000-000000000001', 5, 'To a retired house', '13000000-0000-4000-8000-000000000002');
    raise exception 'HS4 failed: points to a retired house'; exception when check_violation then null; end;
  begin update house set status = 'ACTIVE' where id = '1a000000-0000-4000-8000-0000000000a1'; raise exception 'HS4 failed: house revived';
  exception when check_violation then null; end;
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from house) or exists (select 1 from house_point) then raise exception 'HS4 failed: other school sees houses'; end if;
  raise notice 'HS4 pass';
end $$;
rollback;
\echo houses_test OK
