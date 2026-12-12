class AppNotification {
  final String id;
  final String projectId;
  final String kind;
  final String title;
  final String body;
  final String? linkRoute;
  final DateTime? readAt;
  final DateTime createdAt;

  const AppNotification({
    required this.id,
    required this.projectId,
    required this.kind,
    required this.title,
    required this.body,
    this.linkRoute,
    this.readAt,
    required this.createdAt,
  });

  bool get isUnread => readAt == null;

  AppNotification copyWith({DateTime? readAt}) {
    return AppNotification(
      id: id,
      projectId: projectId,
      kind: kind,
      title: title,
      body: body,
      linkRoute: linkRoute,
      readAt: readAt ?? this.readAt,
      createdAt: createdAt,
    );
  }

  factory AppNotification.fromJson(Map<String, dynamic> json) {
    return AppNotification(
      id: json['id'].toString(),
      projectId: json['projectId'].toString(),
      kind: json['kind'].toString(),
      title: json['title'].toString(),
      body: json['body'].toString(),
      linkRoute: json['linkRoute']?.toString(),
      readAt: json['readAt'] != null
          ? DateTime.parse(json['readAt'].toString())
          : null,
      createdAt: DateTime.parse(json['createdAt'].toString()),
    );
  }
}

class NotificationPage {
  final List<AppNotification> items;
  final int unreadCount;
  final int page;
  final int totalElements;
  final int totalPages;

  const NotificationPage({
    required this.items,
    required this.unreadCount,
    this.page = 0,
    this.totalElements = 0,
    this.totalPages = 1,
  });

  bool get hasMore => page + 1 < totalPages;

  factory NotificationPage.fromJson(Map<String, dynamic> json) {
    final raw = json['items'] as List<dynamic>? ?? const [];
    return NotificationPage(
      items: raw
          .map((e) => AppNotification.fromJson(e as Map<String, dynamic>))
          .toList(),
      unreadCount: (json['unreadCount'] as num?)?.toInt() ?? 0,
      page: (json['page'] as num?)?.toInt() ?? 0,
      totalElements: (json['totalElements'] as num?)?.toInt() ?? raw.length,
      totalPages: (json['totalPages'] as num?)?.toInt() ?? 1,
    );
  }
}

const List<String> _allowedDeepLinkPrefixes = [
  '/tasks/',
  '/chats/',
  '/teams',
  '/github',
  '/employees/',
  '/dashboard',
];

bool isSafeDeepLinkRoute(String? route) {
  if (route == null || !route.startsWith('/') || route.contains('..')) {
    return false;
  }
  return _allowedDeepLinkPrefixes.any((prefix) => route.startsWith(prefix));
}
