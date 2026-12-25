import type { Me } from '../api/types';

/**
 * Which roles the menu shows each role-restricted page to. The pages themselves still decide what a person
 * may do (and a test keeps this table in step with them); this only stops the menu offering dead ends.
 * A page not listed here is always offered. Custom roles see every listed page because what they allow
 * cannot be known here.
 */
const MENU_ROLES: Record<string, readonly string[]> = {
  '/admissions': ['group_admin', 'campus_admin', 'principal'],
  '/settings': ['group_admin', 'campus_admin', 'principal'],
  '/insights': ['group_admin', 'campus_admin', 'principal'],
  '/student-support': ['group_admin', 'campus_admin', 'principal', 'counsellor'],
  '/library': ['group_admin', 'campus_admin', 'principal', 'teacher', 'librarian'],
  '/food': ['group_admin', 'campus_admin', 'principal', 'teacher', 'kitchen_manager'],
  '/support': ['group_admin', 'principal'],
  '/visitors': ['group_admin', 'campus_admin', 'principal', 'teacher', 'front_desk', 'finance_officer'],
  '/transport': ['group_admin', 'campus_admin', 'principal', 'transport_attendant'],
  '/staff-leave': [
    'group_admin',
    'campus_admin',
    'principal',
    'teacher',
    'counsellor',
    'nurse',
    'front_desk',
    'finance_officer',
    'safeguarding_lead',
    'transport_attendant',
  ],
  '/compliance': ['group_admin', 'campus_admin', 'principal'],
  '/activities': ['group_admin', 'campus_admin', 'principal', 'teacher'],
  '/purchasing': ['group_admin', 'campus_admin', 'principal', 'teacher', 'finance_officer'],
  '/facilities': ['group_admin', 'campus_admin', 'principal', 'teacher'],
  '/hostel': ['group_admin', 'campus_admin', 'warden'],
  '/trips': ['group_admin', 'campus_admin', 'principal', 'teacher'],
};

export function menuShows(me: Me, path: string): boolean {
  const roles = MENU_ROLES[path];
  if (!roles) return true;
  if (path === '/support' && me.roles.length === 0 && me.children.length === 0) return true;
  return me.roles.some((r) => roles.includes(r.roleKey) || r.roleKey.startsWith('custom_'));
}

export const MENU_PATHS = Object.keys(MENU_ROLES);
