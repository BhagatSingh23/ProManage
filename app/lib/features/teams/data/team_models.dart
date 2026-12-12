import 'package:promanage_app/features/projects/data/project_models.dart';

enum PreviousLeadRole {
  senior('SENIOR'),
  engineer('ENGINEER'),
  remove('REMOVE');

  final String apiValue;
  const PreviousLeadRole(this.apiValue);
}

class TeamMember {
  final String employeeId;
  final String? userId;
  final String email;
  final String fullName;
  final String? jobTitle;
  final String? department;
  final String? githubUsername;
  final String employeeStatus;
  final String role;
  final DateTime joinedAt;

  const TeamMember({
    required this.employeeId,
    this.userId,
    required this.email,
    required this.fullName,
    this.jobTitle,
    this.department,
    this.githubUsername,
    required this.employeeStatus,
    required this.role,
    required this.joinedAt,
  });

  factory TeamMember.fromJson(Map<String, dynamic> json) {
    return TeamMember(
      employeeId: json['employeeId'].toString(),
      userId: json['userId']?.toString(),
      email: json['email'].toString(),
      fullName: json['fullName'].toString(),
      jobTitle: json['jobTitle']?.toString(),
      department: json['department']?.toString(),
      githubUsername: json['githubUsername']?.toString(),
      employeeStatus: json['employeeStatus'].toString(),
      role: json['role'].toString(),
      joinedAt: DateTime.parse(json['joinedAt'].toString()),
    );
  }
}

class TeamSummary {
  final String id;
  final String projectId;
  final String name;
  final String slug;
  final String? description;
  final String status;
  final TeamMember? lead;
  final String? myRole;
  final int memberCount;
  final DateTime createdAt;
  final DateTime? archivedAt;

  const TeamSummary({
    required this.id,
    required this.projectId,
    required this.name,
    required this.slug,
    this.description,
    required this.status,
    this.lead,
    this.myRole,
    required this.memberCount,
    required this.createdAt,
    this.archivedAt,
  });

  factory TeamSummary.fromJson(Map<String, dynamic> json) {
    return TeamSummary(
      id: json['id'].toString(),
      projectId: json['projectId'].toString(),
      name: json['name'].toString(),
      slug: json['slug'].toString(),
      description: json['description']?.toString(),
      status: json['status'].toString(),
      lead: json['lead'] is Map<String, dynamic>
          ? TeamMember.fromJson(json['lead'] as Map<String, dynamic>)
          : null,
      myRole: json['myRole']?.toString(),
      memberCount: (json['memberCount'] as num?)?.toInt() ?? 0,
      createdAt: DateTime.parse(json['createdAt'].toString()),
      archivedAt: json['archivedAt'] != null
          ? DateTime.parse(json['archivedAt'].toString())
          : null,
    );
  }
}

class TeamDetail {
  final String id;
  final String projectId;
  final String name;
  final String slug;
  final String? description;
  final String status;
  final TeamMember? lead;
  final List<TeamMember> members;
  final DateTime createdAt;
  final DateTime? archivedAt;

  const TeamDetail({
    required this.id,
    required this.projectId,
    required this.name,
    required this.slug,
    this.description,
    required this.status,
    this.lead,
    required this.members,
    required this.createdAt,
    this.archivedAt,
  });

  bool get isArchived => status == 'ARCHIVED';

  String? roleForUser(String? userId) {
    if (userId == null) return null;
    for (final m in members) {
      if (m.userId == userId) return m.role;
    }
    return null;
  }

  factory TeamDetail.fromJson(Map<String, dynamic> json) {
    final rawMembers = (json['members'] as List<dynamic>? ?? const []);
    return TeamDetail(
      id: json['id'].toString(),
      projectId: json['projectId'].toString(),
      name: json['name'].toString(),
      slug: json['slug'].toString(),
      description: json['description']?.toString(),
      status: json['status'].toString(),
      lead: json['lead'] is Map<String, dynamic>
          ? TeamMember.fromJson(json['lead'] as Map<String, dynamic>)
          : null,
      members: rawMembers
          .map((e) => TeamMember.fromJson(e as Map<String, dynamic>))
          .toList(),
      createdAt: DateTime.parse(json['createdAt'].toString()),
      archivedAt: json['archivedAt'] != null
          ? DateTime.parse(json['archivedAt'].toString())
          : null,
    );
  }
}

class ProjectHierarchy {
  final String projectId;
  final String projectName;
  final String projectSlug;
  final ProjectPmSummary? pm;
  final List<TeamDetail> teams;

  const ProjectHierarchy({
    required this.projectId,
    required this.projectName,
    required this.projectSlug,
    this.pm,
    required this.teams,
  });

  factory ProjectHierarchy.fromJson(Map<String, dynamic> json) {
    final rawTeams = (json['teams'] as List<dynamic>? ?? const []);
    return ProjectHierarchy(
      projectId: json['projectId'].toString(),
      projectName: json['projectName'].toString(),
      projectSlug: json['projectSlug'].toString(),
      pm: json['pm'] is Map<String, dynamic>
          ? ProjectPmSummary.fromJson(json['pm'] as Map<String, dynamic>)
          : null,
      teams: rawTeams
          .map((e) => TeamDetail.fromJson(e as Map<String, dynamic>))
          .toList(),
    );
  }
}
