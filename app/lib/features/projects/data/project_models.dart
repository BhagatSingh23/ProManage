class ProjectPmSummary {
  final String userId;
  final String email;
  final String? fullName;

  const ProjectPmSummary({
    required this.userId,
    required this.email,
    this.fullName,
  });

  factory ProjectPmSummary.fromJson(Map<String, dynamic> json) {
    return ProjectPmSummary(
      userId: json['userId'].toString(),
      email: json['email'].toString(),
      fullName: json['fullName']?.toString(),
    );
  }
}

class ProjectSummary {
  final String id;
  final String name;
  final String slug;
  final String? description;
  final ProjectPmSummary? pm;
  final DateTime createdAt;

  const ProjectSummary({
    required this.id,
    required this.name,
    required this.slug,
    this.description,
    this.pm,
    required this.createdAt,
  });

  factory ProjectSummary.fromJson(Map<String, dynamic> json) {
    return ProjectSummary(
      id: json['id'].toString(),
      name: json['name'].toString(),
      slug: json['slug'].toString(),
      description: json['description']?.toString(),
      pm: json['pm'] is Map<String, dynamic>
          ? ProjectPmSummary.fromJson(json['pm'] as Map<String, dynamic>)
          : null,
      createdAt: DateTime.parse(json['createdAt'].toString()),
    );
  }
}
