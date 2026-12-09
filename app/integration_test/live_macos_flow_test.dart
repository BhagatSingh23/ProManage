import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:promanage_app/app.dart';
import 'package:promanage_app/core/storage/token_storage.dart';

Future<void> _waitFor(
  WidgetTester tester,
  Finder finder, {
  Duration timeout = const Duration(seconds: 15),
}) async {
  final deadline = DateTime.now().add(timeout);
  while (DateTime.now().isBefore(deadline)) {
    await tester.pump(const Duration(milliseconds: 100));
    if (finder.evaluate().isNotEmpty) {
      // Allow any page/dialog entrance transition to settle before tapping
      for (var i = 0; i < 6; i++) {
        await tester.pump(const Duration(milliseconds: 80));
      }
      return;
    }
  }
  throw TestFailure('Timed out waiting for $finder');
}

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  const email = String.fromEnvironment(
    'LIVE_PM_EMAIL',
    defaultValue: 'pm@promanage.local',
  );
  const password = String.fromEnvironment('LIVE_PM_PASSWORD');

  testWidgets(
    'live macOS flow: login -> create project -> create/invite employees -> create team -> assign lead -> add member -> hierarchy -> logout',
    (tester) async {
      expect(
        password,
        isNotEmpty,
        reason: 'Pass LIVE_PM_PASSWORD via --dart-define',
      );

      await SecureRefreshTokenStorage().clearRefreshToken();

      await tester.pumpWidget(const ProviderScope(child: ProManageApp()));
      await _waitFor(tester, find.text('Sign in to ProManage'));

      await tester.enterText(
        find.byKey(const Key('login_email_field')),
        email,
      );
      await tester.enterText(
        find.byKey(const Key('login_password_field')),
        password,
      );
      await tester.tap(find.byKey(const Key('login_submit_button')));

      await _waitFor(tester, find.textContaining('Welcome,'));

      if (find.text('No Project Created Yet').evaluate().isEmpty) {
        await _waitFor(
          tester,
          find.byKey(const Key('dashboard_create_project_button')),
        );
      }

      if (find.byKey(const Key('dashboard_create_project_button')).evaluate().isNotEmpty) {
        await tester.tap(
          find.byKey(const Key('dashboard_create_project_button')),
        );
        await _waitFor(tester, find.text('Create Deployment Project'));

        await tester.enterText(
          find.byKey(const Key('project_name_field')),
          'ProManage Desktop Live',
        );
        await tester.pump();
        await tester.enterText(
          find.byKey(const Key('project_description_field')),
          'Created from macOS Flutter app against live Compose backend',
        );
        await tester.tap(find.byKey(const Key('create_project_submit_button')));
        await _waitFor(tester, find.text('ProManage Desktop Live'));
      }

      // 1) Employees: Create UNINVITED employee then invite, plus create & invite second employee
      await tester.tap(find.byKey(const Key('nav_/employees')));
      await _waitFor(tester, find.byKey(const Key('employees_add_button')));

      await tester.tap(find.byKey(const Key('employees_add_button')));
      await _waitFor(tester, find.byKey(const Key('create_employee_email_field')));
      await tester.enterText(
        find.byKey(const Key('create_employee_email_field')),
        'lead-mac@promanage.local',
      );
      await tester.enterText(
        find.byKey(const Key('create_employee_name_field')),
        'Mac Lead',
      );
      await tester.enterText(
        find.byKey(const Key('create_employee_title_field')),
        'Staff Engineer',
      );
      await tester.enterText(
        find.byKey(const Key('create_employee_dept_field')),
        'Platform',
      );
      await tester.enterText(
        find.byKey(const Key('create_employee_github_field')),
        'mac-lead',
      );
      await tester.tap(find.byKey(const Key('create_employee_submit_button')));
      await _waitFor(tester, find.text('Mac Lead'));
      expect(find.text('UNINVITED'), findsOneWidget);

      await tester.tap(find.text('Invite').first);
      await _waitFor(tester, find.text('INVITED'));

      await tester.tap(find.byKey(const Key('employees_add_button')));
      await _waitFor(tester, find.byKey(const Key('create_employee_email_field')));
      await tester.enterText(
        find.byKey(const Key('create_employee_email_field')),
        'eng-mac@promanage.local',
      );
      await tester.enterText(
        find.byKey(const Key('create_employee_name_field')),
        'Mac Engineer',
      );
      await tester.tap(find.byKey(const Key('create_employee_invite_switch')));
      await tester.pump();
      await tester.tap(find.byKey(const Key('create_employee_submit_button')));
      await _waitFor(tester, find.text('Mac Engineer'));

      // 2) Teams: Create Team -> Assign Lead -> Add Member
      await tester.tap(find.byKey(const Key('nav_/teams')));
      await _waitFor(tester, find.byKey(const Key('teams_create_button')));

      await tester.tap(find.byKey(const Key('teams_create_button')));
      await _waitFor(tester, find.byKey(const Key('create_team_name_field')));
      await tester.enterText(
        find.byKey(const Key('create_team_name_field')),
        'Mobile Core',
      );
      await tester.pump();
      await tester.tap(find.byKey(const Key('create_team_submit_button')));

      final mobileTeamTile = find.byKey(const Key('team_row_mobile-core'));
      await _waitFor(tester, find.byKey(const Key('team_row_backend')));
      await tester.scrollUntilVisible(
        mobileTeamTile,
        250,
        scrollable: find.byType(Scrollable).last,
      );
      await tester.tap(mobileTeamTile);
      await _waitFor(tester, find.text('Team Lead: No lead assigned yet'));

      // Assign Mac Lead as LEAD
      await tester.tap(find.byKey(const Key('team_assign_lead_button')));
      await _waitFor(
        tester,
        find.byKey(const Key('assign_lead_employee_dropdown')),
      );
      await tester.tap(
        find.byKey(const Key('assign_lead_employee_dropdown')),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.textContaining('Mac Lead').last);
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const Key('assign_lead_submit_button')));
      await _waitFor(
        tester,
        find.text('Team Lead: Mac Lead (lead-mac@promanage.local)'),
      );

      // Add Mac Engineer as ENGINEER
      await tester.tap(find.byKey(const Key('team_add_member_button')));
      await _waitFor(
        tester,
        find.byKey(const Key('add_member_employee_dropdown')),
      );
      await tester.tap(find.byKey(const Key('add_member_employee_dropdown')));
      await tester.pumpAndSettle();
      await tester.tap(find.textContaining('Mac Engineer').last);
      await tester.pumpAndSettle();
      await tester.tap(find.byKey(const Key('add_member_submit_button')));
      await _waitFor(tester, find.text('Mac Engineer'));

      // 3) Hierarchy: Verify project, team, lead, and member appear in hierarchy view
      await tester.tap(find.byKey(const Key('nav_/teams')));
      await _waitFor(tester, find.byKey(const Key('open_hierarchy_button')));
      await tester.tap(find.byKey(const Key('open_hierarchy_button')));
      await _waitFor(tester, find.textContaining('ProManage Desktop Live'));

      final hierarchyTeam = find.byKey(const Key('hierarchy_team_mobile-core'));
      await tester.scrollUntilVisible(
        hierarchyTeam,
        250,
        scrollable: find.byType(Scrollable).last,
      );
      expect(hierarchyTeam, findsOneWidget);
      expect(find.text('Lead: Mac Lead'), findsOneWidget);
      expect(find.text('Mac Engineer'), findsOneWidget);

      // Sign out cleanly
      await tester.tap(find.byKey(const Key('nav_logout')));
      await _waitFor(tester, find.text('Sign in to ProManage'));
    },
  );
}
