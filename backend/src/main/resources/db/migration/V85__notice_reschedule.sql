-- B116: a waiting notice can be moved to another time, and a failed one can be put back by giving it a new time.
-- Also lets a failed notice be cancelled (the guard in V83 only allowed that from SCHEDULED, though the API offers it).
grant update (send_at) on notice_scheduled to schoomano_app;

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
  if (new.tenant_id, new.campus_id, new.class_section_id, new.title, new.body, new.sms_text, new.created_by, new.created_at)
     is distinct from
     (old.tenant_id, old.campus_id, old.class_section_id, old.title, old.body, old.sms_text, old.created_by, old.created_at) then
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
