# ProManage — SPEC §11 Screen Audit

Date: 2026-12-10
Auditor: Buffy (source inspection, automated tests; no GUI session)
Scope: SPEC §11 "UI" in `docs/SPEC.md` (lines 125-129), read together with the
capability matrix in SPEC §8 and the audit-viewer rules in SPEC §10.
Mode: audit and documentation only. No product code was changed.

**Update 2026-12-10, Stage 4a:** the three P1 findings (F1 project settings,
F2 task due dates, F3 create/activation/assign-lead tests) are implemented.
Affected rows and new evidence are in section 11.

---

## 1. Audit scope and method

### 1.1 Specification version

`docs/SPEC.md`, section 11 (whole section). The section is short, so every
sentence was split into a requirement, and every screen in the list became one
requirement. Section 8 (role capability matrix) and section 10 (notifications,
audit) were used only to judge the authorization and behavior columns; they did
not add separate requirement rows.

### 1.2 What was inspected

- Flutter: router, shell, theme, shared state widgets, every screen and its
  controller/API client under `app/lib/`.
- Backend: controllers, service authorization rules, and the OpenAPI-derived
  authorization matrix (`backend/src/test/resources/authorization-matrix.tsv`).
- Tests: every `app/test/**` widget test and the backend ITs named in the
  matrix.

### 1.3 What was run

| Command | Result |
|---|---|
| `cd app && flutter analyze` | `No issues found! (ran in 2.9s)` |
| `cd app && flutter test` | `02:35 +74: All tests passed!` |
| `cd backend && mvn -B test -Dtest='AuthorizationMatrixIT,TeamAndHierarchyIT' -Dapi.version=1.44` | first attempt failed to start Testcontainers (Postgres/Mongo read timeout, environment); retry: `Tests run: 15, Failures: 0, Errors: 0, Skipped: 0`, `BUILD SUCCESS` |

The first backend attempt is reported as it happened. Its failure was
infrastructure (container sockets reset while Docker was busy), not an
assertion failure. The retry ran the same selection and passed.

### 1.4 GUI limitation

No GUI session was used. Status **PASS** below means the source implements the
behavior *and* an automated test asserts it. Visual layout, keyboard use,
screen-reader output, real Android navigation and dark-mode appearance were
**not** seen. Rows that depend mainly on visuals are marked NOT TESTED even
when the code exists.

---

## 2. Compliance matrix

Status values: PASS / PARTIAL / FAIL / NOT TESTED (definitions from the audit
brief). "State handling" = loading / empty / error / retry / success.

### 2.1 General UI rules (§11 sentences 1-5)

| ID | Requirement | Flutter implementation | Backend support | Authorization | State handling | Interaction | Test evidence | Status | Gap |
|---|---|---|---|---|---|---|---|---|---|
| U-01 | Desktop persistent sidebar with Dashboard, Projects, Teams, Employees, Tasks, Chats, GitHub Activity, Notifications, Settings | `core/widgets/app_shell.dart` `kSidebarItems` (248 px panel at width >= 720) | N/A | Items are not role-filtered; each screen enforces its own rules | Always visible | Tap navigates; active item highlighted; theme toggle and Sign Out at the bottom | `app_router_guard_test.dart` → "every sidebar item is reachable and logout returns to /login" (1280x900) | PASS | None |
| U-02 | Android bottom navigation + drawer | `AppShell`: `NavigationBar` with 4 items (Dashboard, Projects, Chats, Notifications) + `Drawer` with all 9 | N/A | Same as U-01 | N/A | Tap switches route; drawer closes on tap | None at mobile width; the router test uses a desktop surface | NOT TESTED | No widget test renders the shell below 720 px; bottom-bar index falls back to 0 for non-bar routes (Teams, Tasks, GitHub, Settings), so the bar shows Dashboard as selected while another section is open. P2 |
| U-03 | Light theme | `core/theme/app_theme.dart` `AppTheme.light()` (seeded Material 3) | N/A | N/A | N/A | Theme toggle in sidebar and login; `Settings > User Settings` switch | No test asserts colors or `themeMode` | NOT TESTED | Code present; no automated assertion and no visual check. P3 |
| U-04 | Dark theme | `AppTheme.dark()` + `ThemeModeNotifier` (system default, toggle) | N/A | N/A | N/A | Toggle is reachable on login, sidebar and settings | Same as U-03 | NOT TESTED | Same as U-03. P3 |
| U-05 | Every screen has a loading state | `LoadingStateView` used by dashboard, projects, teams, team detail, hierarchy, employees, employee detail, tasks, task detail, chats, chat room, GitHub feed/config, notifications, audit, DLQ | N/A | N/A | Spinner + text | N/A | Loading asserted in teams, employees, chat, notifications, dashboard, GitHub tests | PASS | N/A |
| U-06 | Every screen has an empty state | `EmptyStateView` in dashboard (no project, no teams in scope), projects, teams, hierarchy, tasks, chats, notifications, GitHub feed, audit | N/A | Copy differs for PM vs non-PM where needed | Empty card with optional action | N/A | Asserted for teams, employees, chat rooms, notifications, GitHub feed, dashboard | PASS | Tasks empty state and audit empty state exist in source but are not asserted. P3 |
| U-07 | Every screen has an error state | `ErrorStateView` with retry on every provider-backed screen; 404-specific views on team/employee detail | RFC 7807 errors via `ApiException` | 403 on dashboard judged as "hide" (`dashboard_api.dart` returns null) | Error card + Retry | Retry re-runs the provider | Asserted for teams, employees, chat, notifications, GitHub feed, dashboard, task 404 | PASS | Action-level errors use banners; `ChatsScreen` load error only shows when the list is empty. P3 |
| U-08 | Every screen has a success state | Implicit: content replaces spinner; snackbars on copy; success banner on activation | N/A | N/A | Success is the loaded content | Mutations close dialogs and refresh | Asserted indirectly through loaded views; `markRead` failure is swallowed | PARTIAL | Several mutations give no confirmation (create task, add member, assign lead, archive) and notification read failures are silent. P2 |
| U-09 | No dead navigation items | All 9 sidebar routes and 4 bottom-bar routes render real screens; `ComingSoonScreen` exists but is unused | All sections have endpoints | Per screen | N/A | Navigation test visits all 9 | `app_router_guard_test.dart` | PASS | `ComingSoonScreen` is dead code (P3) |
| U-10 | An unbuilt section shows "coming in phase N" and is tracked in PROGRESS | `features/placeholders/presentation/coming_soon_screen.dart`; no route uses it | N/A | N/A | N/A | N/A | None | PASS | Condition not met: every section is built, so the placeholder is not needed. Keep the widget for future sections or delete it (P3) |

### 2.2 Screens (§11 screen list, in list order)

| ID | Screen | Specification | Flutter implementation | Backend support | Authorization | State handling | Interaction | Test evidence | Status | Gap |
|---|---|---|---|---|---|---|---|---|---|---|
| S-01 | Login | Sign-in screen | `auth/presentation/login_screen.dart` (`/login`) | `AuthController` login/refresh; rate limited | Public; failed login is a uniform 401 | Validation, 401 banner, loading button, redirect on success | Email/password submit, theme toggle | `login_and_token_storage_test.dart` (validation, RFC 7807 banner, token storage, redirect) | PASS | None |
| S-02 | Activation | Activate an invited account | `activation_screen.dart` (`/activate`) | `POST /api/v1/auth/activate`; lifecycle in `AuthLifecycleIT` | Public; single-use token | Form, error banner, success banner + "Proceed to Sign In" | Paste token, name, password | `activation_flow_test.dart` (validation, trimmed token submit, success panel, 410 error banner, double-submit guard); token reuse in `AuthLifecycleIT` | PASS | Token reuse is proven on the backend only; the UI shows any failure as an error banner (tested with a 410) |
| S-03 | Dashboard | Landing screen | `dashboard/presentation/dashboard_screen.dart` | `GET /api/v1/dashboard/summary`; project summary | Leadership section needs PM/LEAD; 403 returns null and hides the section | Loading, empty (no project), error + retry, refresh action | Refresh, jump to project/teams/hierarchy/employees, open notification | `leadership_dashboard_test.dart` (loading/empty/error/retry); login test (welcome, no-project empty state) | PASS | Data is a snapshot: no polling or WebSocket refresh. P2 |
| S-04 | Employee directory | PM directory with search and status filter | `employees/presentation/employees_screen.dart` (`/employees`) | `GET /api/v1/employees` (PM only) | PM only; non-PM gets `_NonPmSelfEmployeeView` | Loading, empty, error + retry, banner for action errors | Search, status filter, create, invite, edit redirect | `employees_screen_test.dart` (states, PM vs non-PM, 409) | PASS | Hard cap `size: 100`, no pagination. P2 |
| S-05 | Employee profile | Detail and PM actions | `employee_detail_screen.dart` (`/employees/:id`) | `GET/PATCH /api/v1/employees/{id}`, invite/suspend/reactivate/leave | PM sees others; other roles may open only their own profile (403 otherwise) | Loading, 404 (no retry), error + retry, action banner | Edit, invite, suspend, reactivate, mark left, open team | `employees_screen_test.dart` (409 when suspending a lead; non-PM self profile) | PASS | No self-service edit for non-PM (backend also PM-gated). P3 |
| S-06 | Team directory | List teams in scope, archived toggle | `teams/presentation/teams_screen.dart` (`/teams`) | `GET /api/v1/teams` | PM sees all; others see own teams only (server-scoped) | Loading, empty, error + retry | Open team, include archived, hierarchy link | `teams_and_hierarchy_test.dart` (states) | PASS | Hard cap `size: 100`, no pagination. P2 |
| S-07 | Team details | Members, roles, lead, status | `team_detail_screen.dart` (`/teams/:id`) | `GET /api/v1/teams/{id}` | Non-member gets 404; PM full; LEAD manage members of own team | Loading, 404 view, error + retry, banners | Open members, role change, archive (PM) | `teams_and_hierarchy_test.dart` (permission-aware for 4 roles, 404, 409) | PASS | None |
| S-08 | Hierarchy visualization | Visual hierarchy of project, PM, teams and members | `hierarchy_screen.dart` (`/hierarchy`) | `GET /api/v1/teams/hierarchy` | PM sees all; others see visible teams; Transfer PM is PM-only (route and server) | Loading, empty, error + retry | Open team, transfer PM (PM) | `teams_and_hierarchy_test.dart` (PM gate + 409) | PARTIAL | It is indented cards with member chips, not a tree/org chart; no connectors, expand/collapse or zoom. P2 |
| S-09 | Create team | PM creates a team, optional initial lead | `TeamsScreen._openCreateTeamDialog` | `POST /api/v1/teams` | PM only (button hidden and server 403) | Form validation, inline dialog error, submitting state | Name/slug/description/lead, submit | `team_workflows_test.dart` (rendered fields, empty name, invalid slug, success with derived slug and initial lead, 409 keeps the dialog open, submit disabled while running) | PASS | None |
| S-10 | Assign lead | Assign or replace a lead with `previousLeadRole` | `TeamDetailScreen._openAssignLeadDialog`, `_openRemoveLeadDialog` | `PUT /api/v1/teams/{id}/lead`; lead removal guard | PM only (button hidden, server 403) | Dialog error banner, busy state | Choose employee, previous-lead action, submit; replacement picker | `team_workflows_test.dart` (submit sends the selected employee and `previousLeadRole`, refreshed detail shows the new lead, 403 keeps the dialog open); role visibility and the sole-lead 409 in `teams_and_hierarchy_test.dart` | PASS | The manual employee-ID fallback (empty directory) is still untested. P3 |
| S-11 | Manage membership | Add, remove, change role | `TeamDetailScreen` member rows and dialogs | `POST/PATCH/DELETE /api/v1/teams/{id}/members...` | PM, or LEAD of that team; leads cannot touch PM/lead rows (server 403/409) | Busy state, banner errors | Add member, role dropdown, remove, remove lead with replacement | `teams_and_hierarchy_test.dart` (remove lead 409, visibility per role) | PARTIAL | Add-member submit and role-change mutation are not asserted. P2 |
| S-12 | Leadership dashboard | PM/lead task and team overview | `DashboardScreen._LeadershipDashboardSection` + `dashboard_controller.dart` | `GET /api/v1/dashboard/summary` | PM project-wide, LEAD own teams, others 403 and section hidden | Loading, empty (no teams), error + retry, include-archived | Toggle archived, open team/tasks/DLQ, view notifications | `leadership_dashboard_test.dart` | PASS | Overdue/upcoming now come from due dates that the create-task form sets (Stage 4a); changing a due date waits for F6. P3 |
| S-13 | Team chat | Realtime team room, history, send, edit, delete, search, attachments | `chats_screen.dart`, `chat_room_screen.dart` | Chat REST + WS ticket; MinIO presign | Active membership; archived rooms read-only; author edits, author/LEAD/PM deletes | Loading, empty, error + retry, reconnect banner, offline chip, search states | Send, retry, edit, delete, search with load-more, attach, load older | `chat_client_and_screens_test.dart`, `chat_3d_test.dart` | PASS | Search highlight scroll uses a fixed 72 px row estimate (approximate jump). P3 |
| S-14 | Leadership chat | One leadership room per lead set, deduped | Same screens; leadership room badge and icon | Chat reconciliation (`ChatReconcilerIT` leadership dedupe) | PM and leads only (membership) | Same as S-13 | Same as S-13 | Backend dedupe tested; no widget test asserts the leadership badge/room | PARTIAL | UI distinction is not asserted; no dedicated leadership-room test. P2 |
| S-15 | GitHub feed | Team-scoped activity feed with filters | `github_feed_view.dart` | `GET /api/v1/github/events` (cursor paging) | Members see own teams; PM can switch to Unassigned | Loading, empty, error + retry, pull-to-refresh, load more | Team/event filters, PM unassigned scope, open chat message | `github_feed_test.dart` (5 tests) | PASS | None |
| S-16 | Repo configuration | PM connects repos, secrets, mappings | `github_config_view.dart`, `github_mapping_editor.dart` | `GithubAdminController` (all PM-only) | PM only (tab hidden, server 403) | Loading, error, one-time secret display, validation | Create connection, rotate/delete, register repo, add/remove mapping | `github_config_test.dart` (PM tab, secret once, errors, glob validation) | PASS | Repo list has no paging (normally small). P3 |
| S-17 | Task board | Board/list of tasks with filters, create, status, due date | `tasks_screen.dart`, `task_controller.dart` | `GET/POST /api/v1/tasks`, `POST /teams/{id}/tasks` | Create shown to PM and team leads; engineers cannot create (server 403) | Loading, empty, error + retry, action banner | Board/List toggle, team/status filter, create dialog, open task | `phase5_ui_test.dart` (6 statuses, role controls, 409, view toggle); `task_due_date_test.dart` (due-date picker, no-date path, board card shows the date) | PASS | No refresh action; hard cap `size: 100`; priority filter is not exposed; SENIOR create is allowed by the API but hidden in the UI. P2 |
| S-18 | Task details | Full task view with lifecycle | `task_detail_screen.dart` (`/tasks/:id`) | `GET/PATCH/DELETE /api/v1/tasks/{id}` | Engineers: status only on own tasks; PM/LEAD full; SENIOR in team | Loading, error + retry, 404 on deleted link, status error banner | Change status, delete (PM/LEAD), copy PR link, see due date | 404 rendering and the due-date chip (`task_due_date_test.dart`); status change on this screen is not tested | PARTIAL | No edit of title, description, assignee, priority, PR URL or due date although the API supports it (F6); no delete confirmation; no status test. P2 |
| S-19 | Notifications | Unread count, history, mark read | `notifications_screen.dart`, `notification_controller.dart` | `GET /api/v1/notifications`, mark-read endpoints | Own notifications only (server-scoped) | Loading, empty, error + retry, unread styling | Unread filter, mark one, mark all, deep link | `phase5_ui_test.dart` (unread filter, mark read, deleted-task 404) | PASS | First 50 only with no paging; 30 s poll; read errors are silent. P2 |
| S-20 | User settings | User preferences | `SettingsScreen._UserSettingsTab` | N/A (client-only theme) | All roles | Static | Toggle dark theme | `phase5_ui_test.dart` asserts admin tabs only | PARTIAL | Screen shows e-mail/role and a theme switch only: no profile edit, password change, or notification preferences. P2 |
| S-21 | Project settings | Manage project settings | `SettingsScreen._ProjectSettingsTab` (form: name, description) | `PATCH /api/v1/projects/current` (new in Stage 4a); `GET /api/v1/projects/current`; Hierarchy link kept | PM only (tab hidden, server `@PreAuthorize` + active-PM membership check) | Loading, error + retry, empty (no project), success banner, field validation | Edit name/description, save, refreshed project state | `project_settings_test.dart` (prefill, save, clear description, empty-name validation, 403 banner, non-PM has no tab); `ProjectSettingsIT` (PM update + audit, 400 cases, 403, 401) | PASS | Slug and the `settings` JSON map are not editable; a name change is not sent to clients live (next refresh only). P3 |
| S-22 | Audit viewer | PM searches and filters the audit log | `SettingsScreen._AuditViewerTab` | `GET /api/v1/admin/audit` (PM only) | PM only (route redirect + server 403) | Loading, empty, error + retry, pagination | Action and target-type filters, apply, previous/next page | `phase5_ui_test.dart` (filters + pagination; PM/non-PM routing) | PARTIAL | No free-text search (actor, target id, date range), even though SPEC §10 says "search and filter"; metadata is shown as a truncated map. P2 |

---

## 3. Counts

After Stage 4a (four rows moved from PARTIAL/NOT TESTED to PASS):

| Status | Count | Requirements |
|---|---|---|
| PASS | 22 | U-01, U-05, U-06, U-07, U-09, U-10; S-01, S-02, S-03, S-04, S-05, S-06, S-07, S-09, S-10, S-12, S-13, S-15, S-16, S-17, S-19, S-21 |
| PARTIAL | 7 | U-08, S-08, S-11, S-14, S-18, S-20, S-22 |
| FAIL | 0 | — |
| NOT TESTED | 3 | U-02, U-03, U-04 |
| **Total** | **32** | 10 general + 22 screens |

---

## 4. Critical authorization and security findings

No P0 defect was found. The main matrix-level results:

1. **Server-side enforcement is real, not just hidden buttons.** `AuthorizationMatrixIT`
   (5 tests, 60 endpoint rows) proves anonymous 401s, PM/leadership 403s, the
   public allowlist, and that a valid token never fails the filter chain. It
   passed in this audit (`Tests run: 15 ... BUILD SUCCESS` together with
   `TeamAndHierarchyIT`).
2. **Non-member team access returns 404**, not 403 (`TeamQueryService`,
   `TeamCommandService.assertCanManageMembers`), so team existence does not leak.
   `TeamAndHierarchyIT` covers this.
3. **Employee profiles:** a non-PM opening another employee gets 403
   (`EmployeeService.getEmployee`); the UI shows a self-profile view instead of
   the directory.
4. **PM transfer:** the client gate (`hierarchy_transfer_pm_button`) is PM-only
   and the endpoint is `@PreAuthorize("hasRole('PM')")`; the backend re-checks
   target eligibility. Defense in depth confirmed.
5. **GitHub configuration:** all `GithubAdminController` methods are PM-only,
   and the Configuration tab is hidden for others.
6. **Audit and DLQ routes:** client-side router redirect plus server 403. The
   tests cover both.
7. **UI/server inconsistency (not a bypass):** the task API lets a SENIOR create
   tasks in their team (`TaskService.requireCreateOrDeletePermission` rejects
   only ENGINEER), but `TasksScreen.canCreateAny` shows "New Task" only for PM
   and team leads. SPEC §8 says SENIOR creation is "delegated", so the API rule
   is defensible, but the product rule must be decided and the UI matched
   (P2). No role can gain access the server allows beyond the above.

## 5. Functional gaps (prioritized)

| ID | Priority | Finding | Evidence | Impact | Proposed remediation |
|---|---|---|---|---|---|
| F1 | P1 | Project settings is a stub | `settings_screen.dart` `_ProjectSettingsTab`; `ProjectController` has no update route | The SPEC screen exists but cannot change anything | **Done in Stage 4a:** `PATCH /api/v1/projects/current` (PM, validated, audited) and a form. See section 11 |
| F2 | P1 | Due dates cannot be set in the UI, yet dashboards report overdue/upcoming | `CreateTaskRequest.dueDate`, `UpdateTaskRequest.dueDate` exist; UI has no field; `DashboardService` computes overdue/upcoming | Overdue and upcoming metrics stay zero for all UI-created tasks; leadership data looks wrong | **Done in Stage 4a for creation and display.** Editing a due date depends on F6 |
| F3 | P1 | Core create flows have no UI test | Create team dialog, activation submit, assign-lead submit | Regressions in the main PM path pass CI | **Done in Stage 4a:** `team_workflows_test.dart`, `activation_flow_test.dart`. See section 11 |
| F4 | P2 | List screens cap results and never page | employees/teams/tasks `size: 100`; notifications `size: 50`; controllers take `page.items` only | Teams/employees/tasks above the cap are invisible | **Done in Stage B.1:** Server pagination on `GET /api/v1/chats` + `"Load more"` pagination on Employees, Teams, Tasks, Notifications, Chats (`stage_b_pagination_and_tree_test.dart`) |
| F5 | P2 | Task screen has no refresh and hides an allowed action | `tasks_screen.dart` app bar; `canCreateAny` | Stale board after external changes; SENIOR cannot create although allowed | **Done in Stage B.4:** Refresh button added; `TeamSummary.myRole` exposed so `SENIOR` sees `New Task` per ADR 0011 (`task_issue_and_edit_test.dart`) |
| F6 | P2 | Task details cannot edit task fields | `task_detail_screen.dart`; API supports PATCH | Typo corrections and reassignment need API access | **Done in Stage B.4:** Full edit dialog (title, description, priority, assignee, due date, PR URL, Issue URL) with `expectedVersion` & 409 banner (`task_issue_and_edit_test.dart`) |
| F7 | P2 | Audit viewer has filters but no search | `_AuditViewerTab` has action/target-type only | Hard to find "what did actor X do to target Y" | **Done in Stage B.5:** Added `actorEmail` & `targetId` filters in `AdminAuditService` + `_AuditViewerTab` (`AdminAuditAndOutboxDlqIT`, `settings_stage_b5_test.dart`) |
| F8 | P2 | Notification and several mutation failures are silent | `notification_controller.dart` catches and ignores; mutations close dialogs without confirmation | User cannot tell that an action failed | **Done in Stage B.1:** `NotificationsScreen` surfaces `actionError` banner on mark-read/mark-all-read failure (`stage_b_pagination_and_tree_test.dart`) |
| F9 | P2 | Hierarchy is a card list, not a visualization | `hierarchy_screen.dart` indented cards | Requirement says "visualization"; large orgs are hard to scan | **Done in Stage B.2:** Visual tree with connectors & expand/collapse at narrow/wide widths (`stage_b_pagination_and_tree_test.dart`) |
| F10 | P2 | Leadership chat has no distinct UI test | `chats_screen.dart` badge logic; only backend dedupe tested | A regression in room labeling would pass tests | **Done in Stage B.5:** Leadership room badge/icon & unread count widget test (`settings_stage_b5_test.dart`) |
| F11 | P2 | User settings is identity + theme only | `_UserSettingsTab` | Users cannot update their own name/password/preferences | **Done in Stage B.5:** Added `POST /api/v1/auth/change-password` & `POST /api/v1/auth/logout-all` + Change Password & Sign Out Everywhere UI (`AuthLifecycleIT`, `settings_stage_b5_test.dart`) |
| F12 | P3 | Mobile shell is untested and selection state is approximate | `AppShell` bottom index fallback | Wrong tab highlight on 5 of 9 routes | **Done in Stage B.6:** `NavigationBar` hides indicator on non-bar routes + narrow-width widget test (`mobile_and_theme_test.dart`) |
| F13 | P3 | Dead placeholder widget | `coming_soon_screen.dart` unused | Maintenance noise | **Done in Stage B.6:** Deleted `app/lib/features/placeholders/` |
| F14 | P3 | Dark/light themes are unverified visually | `app_theme.dart` | Contrast issues would go unnoticed | **Done in Stage B.6:** Light & dark theme widget tests at `380x700` without overflow (`mobile_and_theme_test.dart`) |

## 6. UI/UX gaps

- Success feedback is inconsistent: some dialogs close silently; only copy
  actions show a snackbar.
- Errors on list refresh replace the whole list only when it is empty; on a
  populated chat list a failed refresh changes nothing visible.
- No empty-state action on Tasks ("No tasks yet" has no button), while Teams
  and Employees do offer one.
- Chat search jumps by estimated row height, so the highlight can land off the
  target message.
- The mobile bottom bar does not cover Teams, Tasks, GitHub or Settings; those
  are drawer-only (allowed by SPEC, but the selected tab is wrong there).
- Long lists (members, chips, team cards) have no sort or search; Teams has no
  search while Employees does.

## 7. Missing test coverage

After Stage 4a the first three rows are closed; the rest stay open.

| Area | Missing test |
|---|---|
| ~~Activation UI~~ | Covered by `activation_flow_test.dart` (Stage 4a) |
| ~~Create team~~ | Covered by `team_workflows_test.dart` (Stage 4a) |
| ~~Assign lead~~ | Submit covered by `team_workflows_test.dart`; membership add/role change still open (S-11) |
| ~~Project settings~~ | Covered by `project_settings_test.dart` and `ProjectSettingsIT` (Stage 4a) |
| Task details | status mutation, delete, 409 stale version, field editing (F6) |
| Leadership chat | room labeling and visibility |
| Mobile shell | bottom navigation + drawer at narrow width |
| Themes | light/dark toggle and contrast |
| Lists over the cap | paging behavior |

## 8. Platform-specific verification limits

| Platform | Verified in this audit |
|---|---|
| macOS desktop | Source + tests only; no GUI run |
| Android | Not run; only the default base-URL unit test |
| Windows/Linux | Not run; only the base-URL unit test |
| CI | Workflows exist, never executed (repository not pushed) |

## 9. Evidence index

- `app/lib/core/router/app_router.dart`, `core/widgets/app_shell.dart`,
  `core/widgets/state_views.dart`, `core/theme/app_theme.dart`
- `app/lib/features/**` screens and controllers named in the matrix
- `app/test/core/router/app_router_guard_test.dart`,
  `app/test/features/**`
- `backend/src/main/java/com/promanage/{team,task,user,github,project,dashboard}/**`
- `backend/src/test/resources/authorization-matrix.tsv`,
  `backend/src/test/java/com/promanage/security/AuthorizationMatrixIT.java`
- Run outputs: Flutter `74/74`, `flutter analyze` clean; backend
  `AuthorizationMatrixIT` 5/5 and `TeamAndHierarchyIT` 10/10.

## 10. Prioritized remediation order

1. ~~**F1** project settings (P1)~~ — done in Stage 4a.
2. ~~**F2** task due dates (P1)~~ — done in Stage 4a for creation and display.
3. ~~**F3** tests for create-team, activation and assign-lead (P1)~~ — done in Stage 4a.
4. **F4** paging for teams, employees, tasks, notifications (P2).
5. **F5/F6** task screen refresh, SENIOR rule, task edit (P2).
6. **F7/F8** audit search and visible mutation errors (P2).
7. **F9/F10/F11** hierarchy view, leadership chat test, user settings (P2).
8. **F12-F14** mobile shell test, dead code, theme pass (P3).

---

## 11. Stage 4a remediation evidence (2026-12-10)

Scope: P1 findings only. F4-F14 stay open.

### F1 — Project settings (S-21) — done

| Item | Detail |
|---|---|
| API | `PATCH /api/v1/projects/current` (`ProjectController.updateCurrentProject`), JSON `{name?, description?, clearDescription?}` |
| Authorization | `@PreAuthorize("hasRole('PM')")` plus a service check that the caller is the ACTIVE PM project member; non-PM `403`, anonymous `401` |
| Validation | `@Size(1..150)` name, `@Size(<=2000)` description, blank name `400 invalid-project-name`, no fields `400 no-project-changes` |
| Persistence | `ProjectService.updateCurrentProject` with `findByIdForUpdate`, same transaction as the `PROJECT_UPDATED` audit row (`AuditTrailCoverageIT` asserts the action exists) |
| Flutter | `_ProjectSettingsTab` is now a form (name, description, save, success banner, error banner, loading/error/empty states). `ProjectApi.updateCurrentProject` and `CurrentProjectNotifier.updateProject` refresh `currentProjectProvider` and invalidate `dashboardSummaryProvider` |
| Tests | `ProjectSettingsIT` (4: PM update + audit, clear/no-op, 400 cases, 403 + 401), `project_settings_test.dart` (6) |
| Limit | Slug and the `settings` JSON map are not editable. Deleting a description sends `clearDescription` |

### F2 — Task due dates (S-17, S-18, S-12) — creation done, editing deferred

| Item | Detail |
|---|---|
| Semantics | A picked local calendar day becomes the UTC instant of 23:59:59.999 on that local day (`dueDateToApiInstant`). The backend stores and compares `Instant` values, so "due today" is not overdue during the day. No past-date restriction (SPEC sets none) |
| API | Existing `CreateTaskRequest.dueDate` / `UpdateTaskRequest.dueDate` / `clearDueDate` unchanged. Malformed or impossible values (`not-a-date`, `2027-13-45…`) return `400` (Jackson) |
| Flutter create | Due-date button + `showDatePicker` + clear button in the New Task dialog; the chosen date is converted and sent; no date sends no `dueDate` field |
| Flutter display | Board/list card shows `Due yyyy-MM-dd`; task details shows a `Due:` chip |
| Dashboard refresh | `TasksController.createTask` and `updateTaskStatus` invalidate `dashboardSummaryProvider`, so overdue/upcoming figures reload |
| Editing | **Not in this checkpoint.** Editing a due date needs the task edit form (F6); the API contract already supports it |
| Tests | `task_due_date_test.dart` (3 conversion unit tests: end of local day, midnight/end-of-day boundaries, missing date; 3 widget tests: picker create, no date, card + detail display), `TaskIT` (`dueDateRoundTripsAndMalformedPayloadsAreRejected`, `dashboardCountsOverdueAndUpcomingFromStoredDueDates`) |

### F3 — Core PM workflow widget tests (S-02, S-09, S-10) — done

| Flow | File | Cases |
|---|---|---|
| Create team | `app/test/features/teams/team_workflows_test.dart` | fields render; empty name and bad slug blocked with no request; success sends name, derived slug and initial lead, dialog closes, list refreshes; `409` keeps the dialog open with the message; submit is disabled while the request runs and a second tap sends nothing |
| Activation | `app/test/features/auth/activation_flow_test.dart` | required token and password length; submit trims token and shows the success panel; `410` error banner keeps the form; a second submit while running is blocked |
| Assign lead | `app/test/features/teams/team_workflows_test.dart` | submit sends the selected employee and `previousLeadRole`, refreshed detail shows the new lead; `403` keeps the dialog open with the message |

### Verification (Stage 4a)

| Command | Result |
|---|---|
| `mvn -B clean verify -Dapi.version=1.44` | `Tests run: 212, Failures: 0, Errors: 0, Skipped: 0`, `BUILD SUCCESS` |
| `mvn -B clean verify -Dapi.version=1.44 -Dapp.outbox.dispatcher=postgres` | `Tests run: 212, Failures: 0, Errors: 0, Skipped: 8`, `BUILD SUCCESS` |
| `flutter analyze` | `No issues found!` |
| `flutter test` | `+96: All tests passed!` |
| `flutter build macos --release` | `Built build/macos/Build/Products/Release/promanage_app.app (48.3MB)` |

Not verified: no GUI run, so the settings form, date picker and dialog layouts were
not seen on screen; Android was not built or run.

---

## 12. Stage 4a closure checkpoint (2026-12-11)

Scope: close the open Stage 4a evidence and the performance harness only. Stage 4b
(F4-F14) did not start in this checkpoint. The Stage A-D Final Closure later
closed F4-F14, and the section 14 follow-up records the newest counts.

### F1 re-check — no change

The form calls `PATCH /api/v1/projects/current`, the new name and description
survive a reload, and the tab is PM-only. `ProjectSettingsIT` (4) and
`project_settings_test.dart` (6) pass. The targeted suite
`ProjectSettingsIT,TaskIT,AuditTrailCoverageIT` ran 37 tests with 0 failures.

### F2 — the missing date cases are now covered

`app/test/features/tasks/task_due_date_test.dart` grew from 6 to 11 tests:

| Case | Assertion |
|---|---|
| Future date | The controller sends the picked local day; the board card shows `Due <date>` |
| Past date | A past day is accepted and sent; no client-side block (SPEC sets none) |
| Dashboard refresh after create | The dashboard summary is invalidated once the create succeeds |
| Payload, date set | `DioTaskApi` sends `dueDate` as the UTC instant of the end of the local day |
| Payload, no date | The request body has no `dueDate` key |

Due-date **editing** still waits for F6.

### F3 re-check — no change

Create team, assign lead and activation flows stay covered by
`team_workflows_test.dart` and `activation_flow_test.dart`.

### Verification (closure)

| Command | Result |
|---|---|
| `mvn -B test -Dtest=ProjectSettingsIT,TaskIT,AuditTrailCoverageIT -Dapi.version=1.44` | `Tests run: 37, Failures: 0, Errors: 0`, `BUILD SUCCESS` |
| `mvn -B clean verify -Dapi.version=1.44` | `Tests run: 235, Failures: 0, Errors: 0, Skipped: 0`, `BUILD SUCCESS` |
| `flutter analyze` | `No issues found!` |
| `flutter test` | `117` tests passed |
| `scripts/perf-load.py` (live Compose) | `PASS`, exit 0 - see section 13 |

Flutter test count rose 112 -> 117 and backend 233 -> 235.

---

## 13. Performance harness correction and result (2026-12-11)

`scripts/perf-load.py` was corrected; production code was not weakened.

### What was wrong

| Fault | Fix |
|---|---|
| The script set `APP_AUTH_LOGIN_RATE_LIMIT_MAX_ATTEMPTS`, which is not bound to any property | Correct name is `app.security.login-rate-limit.max-attempts` (`APP_SECURITY_LOGIN_RATE_LIMIT_MAX_ATTEMPTS`) |
| `POST /api/v1/auth/activate` returned `429` at 20 per IP per hour | `APP_SECURITY_ENDPOINT_RATE_LIMITS_ACTIVATE_MAX/_WINDOW` added as a placeholder with the production default |
| `GET /api/v1/ws/ticket` returned `429` at 30 per IP per minute | `APP_SECURITY_ENDPOINT_RATE_LIMITS_WS_TICKET_MAX/_WINDOW` added the same way |
| Team mapping used `POST` and returned `405` | `PUT /api/v1/github/repositories/{rid}/mappings/{teamId}` with `{"eventTypes":["push"]}` |
| The send loop slept after each message, so per-message work lowered the offered rate to 47.2/s | Absolute send schedule: message *n* is due at `start + n/50` s |
| Room membership waited for exactly 4 members | Accepts one consistent `memberCount >= 4`; the PM is also a member (5 observed) |

Defaults in `deploy/docker-compose.yml` stay at the production values. Only the
probe run overrides them, and the overrides are logged in the run output.

### Env binding check

With the overrides set, 25 bad activation calls all returned `400` (no `429`) and
40 of 40 ws-ticket calls returned `200`. The limits still enforce with the
defaults.

### Result (workload unchanged: 120 WS users, 50 msg/s, 100 webhooks/min, concurrent REST, 5 minutes)

| Measure | Result |
|---|---|
| WebSocket ready | `expected=120 ready=120 connect_failures=0 auth_failures=0 sync_failures=0` |
| Messages | `sent=15000 acks=15000` |
| Deliveries | `expected_deliveries=60000 delivered=60000 lost=0 duplicates=0` |
| Error frames | `{}` |
| Fan-out latency | p50 5.5 ms, p95 16.4 ms, p99 178.3 ms, max 1668.4 ms |
| Outbox lag | min 0.242 s, avg 0.836 s, max 2.075 s |
| DLQ | `dlq_count_max=0` |
| Webhooks | 500 sent, 0 failed |
| REST calls | 1352, 0 failed |
| Verdict | `PASS`, exit 0 |

The raw output of this run, with every sample, the summary and the host line, is
`docs/perf/2026-12-11-load.txt`. Earlier failed runs are kept as evidence: the
47.2/s pacing fault run (still 0 loss) and the activation `429` / mapping `405`
runs.

### Host and resource peaks

Apple M3, 8 cores, 8 GB RAM. Docker VM: 8 CPUs, 3.825 GiB. Samples every 12 s:

| Container | Peak memory | Peak CPU |
|---|---|---|
| backend | 840.4 MiB | 129.7% |
| mongo | 247.5 MiB | 73.4% |
| postgres | 95.8 MiB | 22.2% |
| redis | 20.6 MiB | 7.8% |

No WebSocket error was suppressed to get this result. The probe fails on any lost
delivery, duplicate, connect or auth failure, or DLQ growth.

---

## 14. Post-closure ops hardening (2026-12-12)

Scope: operations follow-up only. No new feature.

| Change | Detail | Test |
|---|---|---|
| Load evidence stored | `docs/perf/2026-12-11-load.txt` holds the raw five-minute run (all samples, summary, host line); `RUNBOOK.md` section 11 links it and explains rerun steps and env overrides | Review of the file |
| Production rate-limit guard | `ProductionConfigValidator` rejects the `prod` profile above 100 login attempts/min, 1000 activations/h, 600 ws tickets/min or 600 chat messages/min, and any non-positive limit | `ProductionConfigValidatorTest` (14) |
| Key canary degrade mode | A mismatch logs one error, marks every GitHub connection `secret_unreadable` and keeps the application running; `APP_GITHUB_KEY_MISMATCH_STRICT=true` restores fail-fast | `GithubKeyCanaryCheckerTest` (4) |
| PM visibility | The GitHub Configuration tab shows a red banner that names the affected connections, and each card shows `secret unreadable` | `github_config_test.dart` (7) |

Current counts: backend `244` tests, Flutter `118` tests, `flutter analyze` clean,
macOS release build OK. The banner was not seen on screen (no GUI session).

## Status Summary

- **Done:** all planned phases, the §11 audit, Stage 4a, the Stage A-D final closure (F1-F14), the five-minute performance probe (`PASS`), the production rate-limit guard and the key canary degrade mode. Audit counts above stand at 22 PASS, 7 PARTIAL, 0 FAIL, 3 NOT TESTED.
- **Needs CI:** the four GitHub Actions workflows have not run on GitHub runners (multi-platform builds, security scans, Compose smoke).
- **Needs a device or GUI:** the new GitHub banner, the settings form, the date picker and the dialogs; Android, Windows and Linux runtime; the live macOS GUI integration tests.
- **Known limitations:** no push notifications (no-op sender); no `JWT_SECRET` overlap window; no in-place GitHub key rotation; Android, Windows and Linux never run locally.
