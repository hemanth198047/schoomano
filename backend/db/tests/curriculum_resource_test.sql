-- B180 unit resources. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.unit(ord int default 1) returns uuid language sql as $$
  insert into curriculum_unit (tenant_id, grade_level_id, subject_id, ordinal, title, created_by)
  values ('10000000-0000-4000-8000-000000000001',
          (select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G5'),
          (select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'ENG'),
          ord, 'Resource unit', '13000000-0000-4000-8000-000000000001')
  returning id $$;

-- CR1: links and videos need an https address; books and worksheets may have none; plain http and spaces are refused.
do $$ declare u uuid := pg_temp.unit(); begin
  insert into curriculum_resource (tenant_id, unit_id, kind, title, url, added_by) values
    ('10000000-0000-4000-8000-000000000001', u, 'LINK', 'Grammar guide', 'https://example.org/grammar', '13000000-0000-4000-8000-000000000002'),
    ('10000000-0000-4000-8000-000000000001', u, 'BOOK', 'Reader, chapter 3', null, '13000000-0000-4000-8000-000000000002');
  begin insert into curriculum_resource (tenant_id, unit_id, kind, title, url, added_by) values ('10000000-0000-4000-8000-000000000001', u, 'VIDEO', 'No address', null, '13000000-0000-4000-8000-000000000002');
    raise exception 'CR1 failed: video without an address';
  exception when check_violation then null; end;
  begin insert into curriculum_resource (tenant_id, unit_id, kind, title, url, added_by) values ('10000000-0000-4000-8000-000000000001', u, 'LINK', 'Plain http', 'http://example.org', '13000000-0000-4000-8000-000000000002');
    raise exception 'CR1 failed: http accepted';
  exception when check_violation then null; end;
  begin insert into curriculum_resource (tenant_id, unit_id, kind, title, url, added_by) values ('10000000-0000-4000-8000-000000000001', u, 'LINK', 'Script', 'javascript:alert(1)', '13000000-0000-4000-8000-000000000002');
    raise exception 'CR1 failed: script address accepted';
  exception when check_violation then null; end;
  raise notice 'CR1 pass: https for links and videos';
end $$;

-- CR2: at most 30 in use (taking one down makes room); resources are never edited or deleted; taken down once.
do $$ declare u uuid := pg_temp.unit(2); r uuid; begin
  for i in 1..30 loop
    insert into curriculum_resource (tenant_id, unit_id, kind, title, added_by) values ('10000000-0000-4000-8000-000000000001', u, 'OTHER', 'Item ' || i, '13000000-0000-4000-8000-000000000002');
  end loop;
  begin insert into curriculum_resource (tenant_id, unit_id, kind, title, added_by) values ('10000000-0000-4000-8000-000000000001', u, 'OTHER', 'One too many', '13000000-0000-4000-8000-000000000002');
    raise exception 'CR2 failed: 31st resource accepted';
  exception when check_violation then null; end;
  select id into r from curriculum_resource where unit_id = u and title = 'Item 1';
  update curriculum_resource set removed_by = '13000000-0000-4000-8000-000000000002', removed_at = clock_timestamp() where id = r;
  insert into curriculum_resource (tenant_id, unit_id, kind, title, added_by) values ('10000000-0000-4000-8000-000000000001', u, 'OTHER', 'Room again', '13000000-0000-4000-8000-000000000002');
  begin update curriculum_resource set removed_at = null, removed_by = null where id = r; raise exception 'CR2 failed: brought back';
  exception when check_violation then null; end;
  begin update curriculum_resource set title = 'Edited title' where id = r; raise exception 'CR2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from curriculum_resource where id = r; raise exception 'CR2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  perform set_config('app.tenant_id', '10000000-0000-4000-8000-000000000002', true);
  if (select count(*) from curriculum_resource) <> 0 then raise exception 'CR2 failed: another school sees resources'; end if;
  raise notice 'CR2 pass: capped, taken down once, permanent, isolated';
end $$;
rollback;
