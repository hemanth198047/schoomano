-- B157 / M19 signed consent and medical declaration. A trip can ask for a declaration: when the guardian gives consent they
-- also type their full name as a signature, say what the staff should know about the child's health (or that there is
-- nothing), and give a number that is answered on the day. The declaration is kept with that consent decision. A refusal carries none.
alter table trip add column requires_declaration boolean not null default false;
alter table trip_consent add column signed_name text, add column medical_declaration text, add column emergency_phone text;

create function trip_declaration_guard() returns trigger language plpgsql as $$
declare needs boolean;
begin
  select requires_declaration into needs from trip where tenant_id = new.tenant_id and id = new.trip_id;
  if new.decision = 'DECLINED' or not coalesce(needs, false) then
    if new.signed_name is not null or new.medical_declaration is not null or new.emergency_phone is not null then
      raise exception 'only a consent for a trip that asks for it carries a declaration' using errcode = 'check_violation';
    end if;
    return new;
  end if;
  if new.signed_name is null or char_length(btrim(new.signed_name)) not between 3 and 100 then
    raise exception 'the guardian must sign with their full name' using errcode = 'check_violation';
  end if;
  if new.medical_declaration is null or char_length(btrim(new.medical_declaration)) not between 2 and 1000 then
    raise exception 'a medical declaration is needed (write "none" if there is nothing)' using errcode = 'check_violation';
  end if;
  if new.emergency_phone is null or new.emergency_phone !~ '^\+?[0-9]{8,15}$' then
    raise exception 'a phone number for the day is needed' using errcode = 'check_violation';
  end if;
  return new;
end $$;
create trigger trip_declaration_guard before insert on trip_consent for each row execute function trip_declaration_guard();
