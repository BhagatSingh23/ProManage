class PageResult<T> {
  final List<T> items;
  final int page;
  final int size;
  final int totalElements;
  final int totalPages;

  const PageResult({
    required this.items,
    required this.page,
    required this.size,
    required this.totalElements,
    required this.totalPages,
  });

  factory PageResult.fromJson(
    Map<String, dynamic> json,
    T Function(Map<String, dynamic>) itemParser,
  ) {
    final rawItems = (json['items'] as List<dynamic>? ?? const []);
    return PageResult<T>(
      items: rawItems
          .map((e) => itemParser(e as Map<String, dynamic>))
          .toList(),
      page: (json['page'] as num?)?.toInt() ?? 0,
      size: (json['size'] as num?)?.toInt() ?? 20,
      totalElements: (json['totalElements'] as num?)?.toInt() ?? 0,
      totalPages: (json['totalPages'] as num?)?.toInt() ?? 0,
    );
  }
}

class EmployeeSummary {
  final String id;
  final String projectId;
  final String? userId;
  final String email;
  final String fullName;
  final String? jobTitle;
  final String? department;
  final String? githubUsername;
  final String status;
  final DateTime createdAt;

  const EmployeeSummary({
    required this.id,
    required this.projectId,
    this.userId,
    required this.email,
    required this.fullName,
    this.jobTitle,
    this.department,
    this.githubUsername,
    required this.status,
    required this.createdAt,
  });

  factory EmployeeSummary.fromJson(Map<String, dynamic> json) {
    return EmployeeSummary(
      id: json['id'].toString(),
      projectId: json['projectId'].toString(),
      userId: json['userId']?.toString(),
      email: json['email'].toString(),
      fullName: json['fullName'].toString(),
      jobTitle: json['jobTitle']?.toString(),
      department: json['department']?.toString(),
      githubUsername: json['githubUsername']?.toString(),
      status: json['status'].toString(),
      createdAt: DateTime.parse(json['createdAt'].toString()),
    );
  }
}

class EmployeeTeamAssignment {
  final String teamId;
  final String teamName;
  final String teamSlug;
  final String role;

  const EmployeeTeamAssignment({
    required this.teamId,
    required this.teamName,
    required this.teamSlug,
    required this.role,
  });

  factory EmployeeTeamAssignment.fromJson(Map<String, dynamic> json) {
    return EmployeeTeamAssignment(
      teamId: json['teamId'].toString(),
      teamName: json['teamName'].toString(),
      teamSlug: json['teamSlug'].toString(),
      role: json['role'].toString(),
    );
  }
}

class EmployeeDetail {
  final String id;
  final String projectId;
  final String? userId;
  final String email;
  final String fullName;
  final String? jobTitle;
  final String? department;
  final String? githubUsername;
  final String status;
  final DateTime createdAt;
  final List<EmployeeTeamAssignment> teams;

  const EmployeeDetail({
    required this.id,
    required this.projectId,
    this.userId,
    required this.email,
    required this.fullName,
    this.jobTitle,
    this.department,
    this.githubUsername,
    required this.status,
    required this.createdAt,
    required this.teams,
  });

  factory EmployeeDetail.fromJson(Map<String, dynamic> json) {
    final rawTeams = (json['teams'] as List<dynamic>? ?? const []);
    return EmployeeDetail(
      id: json['id'].toString(),
      projectId: json['projectId'].toString(),
      userId: json['userId']?.toString(),
      email: json['email'].toString(),
      fullName: json['fullName'].toString(),
      jobTitle: json['jobTitle']?.toString(),
      department: json['department']?.toString(),
      githubUsername: json['githubUsername']?.toString(),
      status: json['status'].toString(),
      createdAt: DateTime.parse(json['createdAt'].toString()),
      teams: rawTeams
          .map((e) => EmployeeTeamAssignment.fromJson(e as Map<String, dynamic>))
          .toList(),
    );
  }
}
