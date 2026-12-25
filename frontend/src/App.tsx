import { lazy, Suspense } from 'react';
import { BrowserRouter, Route, Routes } from 'react-router-dom';
import type { Campus, Me } from './api/types';
import { useSession } from './app/session';
import { useApiResource } from './app/useApiResource';
import { menuShows } from './app/menuAccess';
import { AppShell } from './components/AppShell';
import { PageHeader } from './components/PageHeader';
import { ErrorState, LoadingState } from './components/States';
import { AcademicPage } from './pages/AcademicPage';
import { CampusesPage } from './pages/CampusesPage';
import { ImportsPage } from './pages/ImportsPage';
import { DesignSystemPage } from './pages/DesignSystemPage';
import { SettingsPage } from './pages/SettingsPage';
import { StudentProfilePage, StudentsPage } from './pages/StudentsPage';
import { SignInPage } from './pages/SignInPage';
import { TodayPage } from './pages/TodayPage';

// Loaded on first visit so the first screen stays light.
const FeesPage = lazy(() => import('./pages/FeesPage').then((m) => ({ default: m.FeesPage })));
const SupportPage = lazy(() => import('./pages/SupportPage').then((m) => ({ default: m.SupportPage })));
const NoticesPage = lazy(() => import('./pages/NoticesPage').then((m) => ({ default: m.NoticesPage })));
const AssessmentPage = lazy(() =>
  import('./pages/AssessmentPage').then((m) => ({ default: m.AssessmentPage })),
);
const AdmissionsPage = lazy(() =>
  import('./pages/AdmissionsPage').then((m) => ({ default: m.AdmissionsPage })),
);
const LearningPage = lazy(() => import('./pages/LearningPage').then((m) => ({ default: m.LearningPage })));
const InsightsPage = lazy(() => import('./pages/InsightsPage').then((m) => ({ default: m.InsightsPage })));
const WorkflowPage = lazy(() => import('./pages/WorkflowPage').then((m) => ({ default: m.WorkflowPage })));
const IntegrationsPage = lazy(() =>
  import('./pages/IntegrationsPage').then((m) => ({ default: m.IntegrationsPage })),
);
const StaffPage = lazy(() => import('./pages/StaffPage').then((m) => ({ default: m.StaffPage })));
const VisitorsPage = lazy(() => import('./pages/VisitorsPage').then((m) => ({ default: m.VisitorsPage })));
const CompliancePage = lazy(() =>
  import('./pages/CompliancePage').then((m) => ({ default: m.CompliancePage })),
);
const FacilitiesPage = lazy(() =>
  import('./pages/FacilitiesPage').then((m) => ({ default: m.FacilitiesPage })),
);
const LibraryPage = lazy(() => import('./pages/LibraryPage').then((m) => ({ default: m.LibraryPage })));
const FoodPage = lazy(() => import('./pages/FoodPage').then((m) => ({ default: m.FoodPage })));
const HostelPage = lazy(() => import('./pages/HostelPage').then((m) => ({ default: m.HostelPage })));
const TripsPage = lazy(() => import('./pages/TripsPage').then((m) => ({ default: m.TripsPage })));
const ActivitiesPage = lazy(() =>
  import('./pages/ActivitiesPage').then((m) => ({ default: m.ActivitiesPage })),
);
const TransportPage = lazy(() => import('./pages/TransportPage').then((m) => ({ default: m.TransportPage })));
const StaffLeavePage = lazy(() =>
  import('./pages/StaffLeavePage').then((m) => ({ default: m.StaffLeavePage })),
);
const PurchasingPage = lazy(() =>
  import('./pages/PurchasingPage').then((m) => ({ default: m.PurchasingPage })),
);
const HealthPage = lazy(() => import('./pages/HealthPage').then((m) => ({ default: m.HealthPage })));
const SafeguardingPage = lazy(() =>
  import('./pages/SafeguardingPage').then((m) => ({ default: m.SafeguardingPage })),
);
const StudentSupportPage = lazy(() =>
  import('./pages/StudentSupportPage').then((m) => ({ default: m.StudentSupportPage })),
);
const AttendancePage = lazy(() =>
  import('./pages/AttendancePage').then((m) => ({ default: m.AttendancePage })),
);
const TimetablePage = lazy(() => import('./pages/TimetablePage').then((m) => ({ default: m.TimetablePage })));

export function App() {
  const { session } = useSession();
  return <BrowserRouter>{session ? <SignedIn /> : <SignInPage />}</BrowserRouter>;
}

function SignedIn() {
  const { signOut, selectedCampusId, setSelectedCampusId } = useSession();
  const [me, reloadMe] = useApiResource<Me>('/api/v1/me');
  const [campuses] = useApiResource<Campus[]>('/api/v1/campuses');

  if (me.status === 'loading') return <LoadingState label="Opening your school" />;
  if (me.status === 'error') {
    return (
      <main id="main" className="signin">
        <ErrorState error={me.error} onRetry={reloadMe} />
        <button type="button" className="btn btn--quiet" onClick={signOut}>
          Back to sign in
        </button>
      </main>
    );
  }

  return (
    <AppShell
      onSignOut={signOut}
      showItem={(path) => menuShows(me.data, path)}
      scope={{
        groupName: me.data.tenant.name,
        campuses: campuses.status === 'ready' ? campuses.data.map((c) => ({ id: c.id, name: c.name })) : [],
        selectedCampusId,
        onSelectCampus: setSelectedCampusId,
        personName: me.data.displayName,
      }}
    >
      <Routes>
        <Route path="/" element={<TodayPage me={me.data} />} />
        <Route
          path="/students"
          element={
            <StudentsPage
              campuses={campuses.status === 'ready' ? campuses.data : []}
              selectedCampusId={selectedCampusId}
            />
          }
        />
        <Route path="/students/:studentId" element={<StudentProfilePage me={me.data} />} />
        <Route path="/campuses" element={<CampusesPage />} />
        <Route
          path="/academic"
          element={
            <AcademicPage
              me={me.data}
              campuses={campuses.status === 'ready' ? campuses.data : []}
              selectedCampusId={selectedCampusId}
            />
          }
        />
        <Route
          path="/imports"
          element={
            <ImportsPage
              me={me.data}
              campuses={campuses.status === 'ready' ? campuses.data : []}
              selectedCampusId={selectedCampusId}
            />
          }
        />
        <Route
          path="/notices"
          element={
            <Suspense fallback={<LoadingState label="Opening notices" />}>
              <NoticesPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/fees"
          element={
            <Suspense fallback={<LoadingState label="Opening fees" />}>
              <FeesPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/support"
          element={
            <Suspense fallback={<LoadingState label="Opening support" />}>
              <SupportPage me={me.data} />
            </Suspense>
          }
        />
        <Route
          path="/attendance"
          element={
            <Suspense fallback={<LoadingState label="Opening attendance" />}>
              <AttendancePage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/admissions"
          element={
            <Suspense fallback={<LoadingState label="Opening admissions" />}>
              <AdmissionsPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/learning"
          element={
            <Suspense fallback={<LoadingState label="Opening syllabus and homework" />}>
              <LearningPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/insights"
          element={
            <Suspense fallback={<LoadingState label="Opening insights" />}>
              <InsightsPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/compliance"
          element={
            <Suspense fallback={<LoadingState label="Opening compliance" />}>
              <CompliancePage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/workflow"
          element={
            <Suspense fallback={<LoadingState label="Opening approvals" />}>
              <WorkflowPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/visitors"
          element={
            <Suspense fallback={<LoadingState label="Opening visitors" />}>
              <VisitorsPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/integrations"
          element={
            <Suspense fallback={<LoadingState label="Opening integrations" />}>
              <IntegrationsPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/staff"
          element={
            <Suspense fallback={<LoadingState label="Opening staff" />}>
              <StaffPage me={me.data} campuses={campuses.status === 'ready' ? campuses.data : []} />
            </Suspense>
          }
        />
        <Route
          path="/facilities"
          element={
            <Suspense fallback={<LoadingState label="Opening facilities" />}>
              <FacilitiesPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/library"
          element={
            <Suspense fallback={<LoadingState label="Opening library" />}>
              <LibraryPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/food"
          element={
            <Suspense fallback={<LoadingState label="Opening food" />}>
              <FoodPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/hostel"
          element={
            <Suspense fallback={<LoadingState label="Opening hostel" />}>
              <HostelPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/trips"
          element={
            <Suspense fallback={<LoadingState label="Opening trips" />}>
              <TripsPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/activities"
          element={
            <Suspense fallback={<LoadingState label="Opening activities" />}>
              <ActivitiesPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/transport"
          element={
            <Suspense fallback={<LoadingState label="Opening transport" />}>
              <TransportPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/staff-leave"
          element={
            <Suspense fallback={<LoadingState label="Opening staff and leave" />}>
              <StaffLeavePage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/purchasing"
          element={
            <Suspense fallback={<LoadingState label="Opening purchasing" />}>
              <PurchasingPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/health"
          element={
            <Suspense fallback={<LoadingState label="Opening health" />}>
              <HealthPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/safeguarding"
          element={
            <Suspense fallback={<LoadingState label="Opening safeguarding" />}>
              <SafeguardingPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/student-support"
          element={
            <Suspense fallback={<LoadingState label="Opening student support" />}>
              <StudentSupportPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/assessment"
          element={
            <Suspense fallback={<LoadingState label="Opening marks and reports" />}>
              <AssessmentPage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route
          path="/timetable"
          element={
            <Suspense fallback={<LoadingState label="Opening the timetable" />}>
              <TimetablePage
                me={me.data}
                campuses={campuses.status === 'ready' ? campuses.data : []}
                selectedCampusId={selectedCampusId}
              />
            </Suspense>
          }
        />
        <Route path="/settings" element={<SettingsPage me={me.data} />} />
        <Route path="/design-system" element={<DesignSystemPage />} />
        <Route
          path="*"
          element={<PageHeader title="Page not found" lead="Use the menu to find what you need." />}
        />
      </Routes>
    </AppShell>
  );
}
