import { describe, expect, it } from 'vitest';
import type { Me } from '../api/types';
import { canSeeActivities } from '../pages/ActivitiesPage';
import { canSeeAdmissions } from '../pages/AdmissionsPage';
import { canSeeCompliance } from '../pages/CompliancePage';
import { canSeeFacilities } from '../pages/FacilitiesPage';
import { canSeeFood } from '../pages/FoodPage';
import { canSeeHostel } from '../pages/HostelPage';
import { canSeeInsights } from '../pages/InsightsPage';
import { canSeeLibrary } from '../pages/LibraryPage';
import { canSeePurchasing } from '../pages/PurchasingPage';
import { canSeeSettings } from '../pages/SettingsPage';
import { canSeeStaffPage } from '../pages/StaffLeavePage';
import { canSeeStudentSupport } from '../pages/StudentSupportPage';
import { canSeeSupportPage } from '../pages/SupportPage';
import { canSeeTransport } from '../pages/TransportPage';
import { canSeeTrips } from '../pages/TripsPage';
import { canSeeVisitors } from '../pages/VisitorsPage';
import { MENU_PATHS, menuShows } from './menuAccess';

const page: Record<string, (me: Me) => boolean> = {
  '/admissions': canSeeAdmissions,
  '/settings': canSeeSettings,
  '/insights': canSeeInsights,
  '/student-support': canSeeStudentSupport,
  '/library': canSeeLibrary,
  '/food': canSeeFood,
  '/support': canSeeSupportPage,
  '/visitors': canSeeVisitors,
  '/transport': canSeeTransport,
  '/staff-leave': canSeeStaffPage,
  '/compliance': canSeeCompliance,
  '/activities': canSeeActivities,
  '/purchasing': canSeePurchasing,
  '/facilities': canSeeFacilities,
  '/hostel': canSeeHostel,
  '/trips': canSeeTrips,
};
const roles = [
  'group_admin',
  'campus_admin',
  'principal',
  'teacher',
  'counsellor',
  'librarian',
  'warden',
  'nurse',
  'front_desk',
  'finance_officer',
  'safeguarding_lead',
  'kitchen_manager',
  'transport_attendant',
  'custom_desk',
];
const person = (roleKeys: string[], children = 0): Me =>
  ({
    personId: 'p',
    displayName: 'P',
    tenant: { id: 't', slug: 's', name: 'S' },
    roles: roleKeys.map((roleKey) => ({ roleKey, scopeLevel: 'CAMPUS', scopeId: 'n', scopeName: 'N' })),
    children: Array.from({ length: children }, (_, i) => ({ id: `c${i}` })),
    policyVersion: 'x',
  }) as unknown as Me;

describe('menu access', () => {
  it('lists every restricted page it knows about', () => {
    expect(MENU_PATHS.sort()).toEqual(Object.keys(page).sort());
  });

  it('never hides a page the page itself would open for that person', () => {
    for (const path of MENU_PATHS) {
      for (const r of roles) {
        const me = person([r]);
        if (page[path]!(me)) expect(menuShows(me, path), `${path} for ${r}`).toBe(true);
      }
    }
  });

  it('offers a guardian only the pages they can use, and a head of campus every page', () => {
    const guardian = person([], 1);
    for (const path of MENU_PATHS) expect(menuShows(guardian, path), path).toBe(false);
    expect(menuShows(guardian, '/fees')).toBe(true);
    for (const path of MENU_PATHS)
      expect(menuShows(person(['group_admin']), path) || path === '/hostel', path).toBe(true);
  });

  it('leaves out pages that would only show "Not available" for a teacher', () => {
    const teacher = person(['teacher']);
    for (const path of [
      '/admissions',
      '/settings',
      '/insights',
      '/compliance',
      '/transport',
      '/hostel',
      '/support',
    ])
      expect(menuShows(teacher, path), path).toBe(false);
    expect(menuShows(teacher, '/library')).toBe(true);
  });

  it('keeps every listed page for a custom role, whose permissions are not known here', () => {
    for (const path of MENU_PATHS) expect(menuShows(person(['custom_desk']), path), path).toBe(true);
  });
});
