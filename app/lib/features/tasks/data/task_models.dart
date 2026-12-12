enum TaskStatus {
  backlog('BACKLOG', 'Backlog'),
  todo('TODO', 'To Do'),
  inProgress('IN_PROGRESS', 'In Progress'),
  inReview('IN_REVIEW', 'In Review'),
  blocked('BLOCKED', 'Blocked'),
  completed('COMPLETED', 'Completed');

  final String apiValue;
  final String label;

  const TaskStatus(this.apiValue, this.label);

  static TaskStatus fromApi(String? value) {
    return TaskStatus.values.firstWhere(
      (s) => s.apiValue == value,
      orElse: () => TaskStatus.todo,
    );
  }
}

enum TaskPriority {
  low('LOW', 'Low'),
  medium('MEDIUM', 'Medium'),
  high('HIGH', 'High'),
  urgent('URGENT', 'Urgent');

  final String apiValue;
  final String label;

  const TaskPriority(this.apiValue, this.label);

  static TaskPriority fromApi(String? value) {
    return TaskPriority.values.firstWhere(
      (p) => p.apiValue == value,
      orElse: () => TaskPriority.medium,
    );
  }
}

/// Converts a calendar date picked in the local zone to the UTC instant of the
/// end of that local day. The backend stores and compares [Instant] values, so
/// a task due "today" stays open until the local day is over.
DateTime dueDateToApiInstant(DateTime localDate) {
  return DateTime(
    localDate.year,
    localDate.month,
    localDate.day,
    23,
    59,
    59,
    999,
  ).toUtc();
}

/// Returns the local calendar date of an API due-date instant, or null.
DateTime? dueDateLocalDay(DateTime? dueDate) {
  if (dueDate == null) return null;
  final local = dueDate.toLocal();
  return DateTime(local.year, local.month, local.day);
}

/// Formats a due date as `yyyy-MM-dd` in the local zone.
String formatDueDate(DateTime? dueDate) {
  final day = dueDateLocalDay(dueDate);
  if (day == null) return '';
  final mm = day.month.toString().padLeft(2, '0');
  final dd = day.day.toString().padLeft(2, '0');
  return '${day.year}-$mm-$dd';
}

class TaskItem {
  final String id;
  final String projectId;
  final String teamId;
  final String teamName;
  final String title;
  final String? description;
  final TaskStatus status;
  final TaskPriority priority;
  final String? assigneeEmployeeId;
  final String? assigneeName;
  final String createdByUserId;
  final String? githubPrUrl;
  final String? githubIssueUrl;
  final int? githubIssueNumber;
  final int? githubRepoId;
  final DateTime? dueDate;
  final int version;
  final DateTime createdAt;
  final DateTime updatedAt;

  const TaskItem({
    required this.id,
    required this.projectId,
    required this.teamId,
    required this.teamName,
    required this.title,
    this.description,
    required this.status,
    required this.priority,
    this.assigneeEmployeeId,
    this.assigneeName,
    required this.createdByUserId,
    this.githubPrUrl,
    this.githubIssueUrl,
    this.githubIssueNumber,
    this.githubRepoId,
    this.dueDate,
    required this.version,
    required this.createdAt,
    required this.updatedAt,
  });

  factory TaskItem.fromJson(Map<String, dynamic> json) {
    return TaskItem(
      id: json['id'].toString(),
      projectId: json['projectId'].toString(),
      teamId: json['teamId'].toString(),
      teamName: json['teamName']?.toString() ?? 'Team',
      title: json['title'].toString(),
      description: json['description']?.toString(),
      status: TaskStatus.fromApi(json['status']?.toString()),
      priority: TaskPriority.fromApi(json['priority']?.toString()),
      assigneeEmployeeId: json['assigneeEmployeeId']?.toString(),
      assigneeName: json['assigneeName']?.toString(),
      createdByUserId: json['createdByUserId'].toString(),
      githubPrUrl: json['githubPrUrl']?.toString(),
      githubIssueUrl: json['githubIssueUrl']?.toString(),
      githubIssueNumber: (json['githubIssueNumber'] as num?)?.toInt(),
      githubRepoId: (json['githubRepoId'] as num?)?.toInt(),
      dueDate: json['dueDate'] != null
          ? DateTime.parse(json['dueDate'].toString())
          : null,
      version: (json['version'] as num?)?.toInt() ?? 0,
      createdAt: DateTime.parse(json['createdAt'].toString()),
      updatedAt: DateTime.parse(json['updatedAt'].toString()),
    );
  }
}

class TaskPage {
  final List<TaskItem> items;
  final int page;
  final int size;
  final int totalElements;
  final int totalPages;

  const TaskPage({
    required this.items,
    required this.page,
    required this.size,
    required this.totalElements,
    required this.totalPages,
  });

  bool get hasMore => page + 1 < totalPages;

  factory TaskPage.fromJson(Map<String, dynamic> json) {
    final raw = json['items'] as List<dynamic>? ?? const [];
    return TaskPage(
      items: raw.map((e) => TaskItem.fromJson(e as Map<String, dynamic>)).toList(),
      page: (json['page'] as num?)?.toInt() ?? 0,
      size: (json['size'] as num?)?.toInt() ?? 25,
      totalElements: (json['totalElements'] as num?)?.toInt() ?? 0,
      totalPages: (json['totalPages'] as num?)?.toInt() ?? 0,
    );
  }
}
