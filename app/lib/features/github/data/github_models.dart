class GithubConnection {
  final String id;
  final String projectId;
  final String name;
  final String status;
  final bool notifyUnassignedRepoEvents;
  final bool secretUnreadable;
  final String webhookPath;
  final DateTime? secretCreatedAt;
  final DateTime createdAt;
  final DateTime updatedAt;

  const GithubConnection({
    required this.id,
    required this.projectId,
    required this.name,
    required this.status,
    required this.notifyUnassignedRepoEvents,
    this.secretUnreadable = false,
    required this.webhookPath,
    this.secretCreatedAt,
    required this.createdAt,
    required this.updatedAt,
  });

  bool get isActive => status == 'ACTIVE';

  factory GithubConnection.fromJson(Map<String, dynamic> json) {
    return GithubConnection(
      id: json['id'].toString(),
      projectId: json['projectId'].toString(),
      name: json['name']?.toString() ?? '',
      status: json['status']?.toString() ?? 'ACTIVE',
      notifyUnassignedRepoEvents:
          json['notifyUnassignedRepoEvents'] as bool? ?? false,
      secretUnreadable: json['secretUnreadable'] as bool? ?? false,
      webhookPath: json['webhookPath']?.toString() ?? '',
      secretCreatedAt: json['secretCreatedAt'] != null
          ? DateTime.parse(json['secretCreatedAt'].toString())
          : null,
      createdAt: DateTime.parse(json['createdAt'].toString()),
      updatedAt: DateTime.parse(json['updatedAt'].toString()),
    );
  }
}

class CreatedGithubConnection {
  final GithubConnection connection;
  final String secret;

  const CreatedGithubConnection({required this.connection, required this.secret});

  factory CreatedGithubConnection.fromJson(Map<String, dynamic> json) {
    return CreatedGithubConnection(
      connection: GithubConnection.fromJson(
        json['connection'] as Map<String, dynamic>,
      ),
      secret: json['secret']?.toString() ?? '',
    );
  }
}

class GithubRepository {
  final String id;
  final String connectionId;
  final int githubRepoId;
  final String fullName;
  final DateTime createdAt;
  final DateTime updatedAt;

  const GithubRepository({
    required this.id,
    required this.connectionId,
    required this.githubRepoId,
    required this.fullName,
    required this.createdAt,
    required this.updatedAt,
  });

  factory GithubRepository.fromJson(Map<String, dynamic> json) {
    return GithubRepository(
      id: json['id'].toString(),
      connectionId: json['connectionId'].toString(),
      githubRepoId: (json['githubRepoId'] as num).toInt(),
      fullName: json['fullName']?.toString() ?? '',
      createdAt: DateTime.parse(json['createdAt'].toString()),
      updatedAt: DateTime.parse(json['updatedAt'].toString()),
    );
  }
}

class GithubMapping {
  final String id;
  final String projectId;
  final String repositoryId;
  final String teamId;
  final String? teamName;
  final List<String> eventTypes;
  final List<String> branchPatterns;
  final List<String> labels;

  const GithubMapping({
    required this.id,
    required this.projectId,
    required this.repositoryId,
    required this.teamId,
    this.teamName,
    required this.eventTypes,
    required this.branchPatterns,
    required this.labels,
  });

  factory GithubMapping.fromJson(Map<String, dynamic> json) {
    List<String> list(String key) => (json[key] as List<dynamic>? ?? const [])
        .map((e) => e.toString())
        .toList();
    return GithubMapping(
      id: json['id'].toString(),
      projectId: json['projectId'].toString(),
      repositoryId: json['repositoryId'].toString(),
      teamId: json['teamId'].toString(),
      teamName: json['teamName']?.toString(),
      eventTypes: list('eventTypes'),
      branchPatterns: list('branchPatterns'),
      labels: list('labels'),
    );
  }
}

class GithubFeedItem {
  final String eventId;
  final String deliveryId;
  final String? repositoryId;
  final int? githubRepoId;
  final String? repoFullName;
  final String? teamId;
  final String? teamName;
  final String eventName;
  final String? actorLogin;
  final String? actorEmployeeId;
  final String? actorName;
  final String? branch;
  final String? tag;
  final bool branchCreate;
  final bool branchDelete;
  final bool forcePush;
  final int? prNumber;
  final String? prTitle;
  final String? url;
  final int? commitCount;
  final String? conclusion;
  final String? workflowName;
  final String summary;
  final String status;
  final DateTime occurredAt;

  const GithubFeedItem({
    required this.eventId,
    required this.deliveryId,
    this.repositoryId,
    this.githubRepoId,
    this.repoFullName,
    this.teamId,
    this.teamName,
    required this.eventName,
    this.actorLogin,
    this.actorEmployeeId,
    this.actorName,
    this.branch,
    this.tag,
    required this.branchCreate,
    required this.branchDelete,
    required this.forcePush,
    this.prNumber,
    this.prTitle,
    this.url,
    this.commitCount,
    this.conclusion,
    this.workflowName,
    required this.summary,
    required this.status,
    required this.occurredAt,
  });

  bool get isUnassigned => status == 'UNASSIGNED';

  factory GithubFeedItem.fromJson(Map<String, dynamic> json) {
    return GithubFeedItem(
      eventId: json['eventId'].toString(),
      deliveryId: json['deliveryId']?.toString() ?? '',
      repositoryId: json['repositoryId']?.toString(),
      githubRepoId: (json['githubRepoId'] as num?)?.toInt(),
      repoFullName: json['repoFullName']?.toString(),
      teamId: json['teamId']?.toString(),
      teamName: json['teamName']?.toString(),
      eventName: json['eventName']?.toString() ?? 'push',
      actorLogin: json['actorLogin']?.toString(),
      actorEmployeeId: json['actorEmployeeId']?.toString(),
      actorName: json['actorName']?.toString(),
      branch: json['branch']?.toString(),
      tag: json['tag']?.toString(),
      branchCreate: json['branchCreate'] as bool? ?? false,
      branchDelete: json['branchDelete'] as bool? ?? false,
      forcePush: json['forcePush'] as bool? ?? false,
      prNumber: (json['prNumber'] as num?)?.toInt(),
      prTitle: json['prTitle']?.toString(),
      url: json['url']?.toString(),
      commitCount: (json['commitCount'] as num?)?.toInt(),
      conclusion: json['conclusion']?.toString(),
      workflowName: json['workflowName']?.toString(),
      summary: json['summary']?.toString() ?? '',
      status: json['status']?.toString() ?? 'DELIVERED',
      occurredAt: DateTime.parse(json['occurredAt'].toString()),
    );
  }
}

class GithubFeedPage {
  final List<GithubFeedItem> items;
  final String? nextCursor;
  final bool hasMore;

  const GithubFeedPage({
    required this.items,
    this.nextCursor,
    required this.hasMore,
  });

  factory GithubFeedPage.fromJson(Map<String, dynamic> json) {
    final raw = json['items'] as List<dynamic>? ?? const [];
    return GithubFeedPage(
      items: raw
          .map((e) => GithubFeedItem.fromJson(e as Map<String, dynamic>))
          .toList(),
      nextCursor: json['nextCursor']?.toString(),
      hasMore: json['hasMore'] as bool? ?? false,
    );
  }
}

const List<String> kGithubEventTypes = [
  'push',
  'pull_request.opened',
  'pull_request.closed',
  'pull_request.merged',
  'workflow_run.completed',
];

String githubEventLabel(String eventName) {
  return switch (eventName) {
    'push' => 'Push',
    'pull_request.opened' => 'PR opened',
    'pull_request.closed' => 'PR closed',
    'pull_request.merged' => 'PR merged',
    'workflow_run.completed' => 'Workflow run',
    _ => eventName,
  };
}
