import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';

class AuditLogEntry {
  final String id;
  final String? actorEmail;
  final String action;
  final String targetType;
  final String targetId;
  final Map<String, dynamic> metadata;
  final DateTime createdAt;

  const AuditLogEntry({
    required this.id,
    this.actorEmail,
    required this.action,
    required this.targetType,
    required this.targetId,
    required this.metadata,
    required this.createdAt,
  });

  factory AuditLogEntry.fromJson(Map<String, dynamic> json) {
    return AuditLogEntry(
      id: json['id'].toString(),
      actorEmail: json['actorEmail']?.toString(),
      action: json['action'].toString(),
      targetType: json['targetType'].toString(),
      targetId: json['targetId'].toString(),
      metadata: json['metadata'] is Map<String, dynamic>
          ? json['metadata'] as Map<String, dynamic>
          : const {},
      createdAt: DateTime.parse(json['createdAt'].toString()),
    );
  }
}

class AuditLogPage {
  final List<AuditLogEntry> items;
  final int page;
  final int totalPages;
  final int totalElements;

  const AuditLogPage({
    required this.items,
    required this.page,
    required this.totalPages,
    required this.totalElements,
  });

  factory AuditLogPage.fromJson(Map<String, dynamic> json) {
    final raw = json['items'] as List<dynamic>? ?? const [];
    return AuditLogPage(
      items: raw
          .map((e) => AuditLogEntry.fromJson(e as Map<String, dynamic>))
          .toList(),
      page: (json['page'] as num?)?.toInt() ?? 0,
      totalPages: (json['totalPages'] as num?)?.toInt() ?? 0,
      totalElements: (json['totalElements'] as num?)?.toInt() ?? 0,
    );
  }
}

class DeadOutboxEntry {
  final String id;
  final String aggregateType;
  final String aggregateId;
  final String eventType;
  final int attempts;
  final int maxAttempts;
  final String? lastError;
  final DateTime createdAt;

  const DeadOutboxEntry({
    required this.id,
    required this.aggregateType,
    required this.aggregateId,
    required this.eventType,
    required this.attempts,
    required this.maxAttempts,
    this.lastError,
    required this.createdAt,
  });

  factory DeadOutboxEntry.fromJson(Map<String, dynamic> json) {
    return DeadOutboxEntry(
      id: json['id'].toString(),
      aggregateType: json['aggregateType'].toString(),
      aggregateId: json['aggregateId'].toString(),
      eventType: json['eventType'].toString(),
      attempts: (json['attempts'] as num?)?.toInt() ?? 0,
      maxAttempts: (json['maxAttempts'] as num?)?.toInt() ?? 0,
      lastError: json['lastError']?.toString(),
      createdAt: DateTime.parse(json['createdAt'].toString()),
    );
  }
}

class DlqSummary {
  final int deadPostgresCount;
  final int dlqStreamLength;
  final String dlqStreamKey;
  final String? dlqStreamNote;

  const DlqSummary({
    required this.deadPostgresCount,
    required this.dlqStreamLength,
    required this.dlqStreamKey,
    this.dlqStreamNote,
  });

  factory DlqSummary.fromJson(Map<String, dynamic> json) {
    return DlqSummary(
      deadPostgresCount: (json['deadPostgresCount'] as num?)?.toInt() ?? 0,
      dlqStreamLength: (json['dlqStreamLength'] as num?)?.toInt() ?? 0,
      dlqStreamKey: json['dlqStreamKey']?.toString() ?? 'promanage:outbox:dlq',
      dlqStreamNote: json['dlqStreamNote']?.toString(),
    );
  }
}

abstract class AdminApi {
  Future<AuditLogPage> listAuditLogs({
    String? action,
    String? targetType,
    String? targetId,
    String? actorEmail,
    int page = 0,
    int size = 20,
  });

  Future<List<DeadOutboxEntry>> listDeadOutbox({int page = 0, int size = 25});

  Future<DlqSummary> getDlqSummary();

  Future<void> retryDeadEvent(String eventId);
}

class DioAdminApi implements AdminApi {
  final Dio _dio;

  DioAdminApi(this._dio);

  @override
  Future<AuditLogPage> listAuditLogs({
    String? action,
    String? targetType,
    String? targetId,
    String? actorEmail,
    int page = 0,
    int size = 20,
  }) async {
    try {
      final res = await _dio.get<Map<String, dynamic>>(
        '/api/v1/admin/audit-logs',
        queryParameters: {
          'page': page,
          'size': size,
          if (action != null && action.isNotEmpty) 'action': action,
          if (targetType != null && targetType.isNotEmpty)
            'targetType': targetType,
          if (targetId != null && targetId.isNotEmpty) 'targetId': targetId,
          if (actorEmail != null && actorEmail.isNotEmpty)
            'actorEmail': actorEmail,
        },
      );
      return AuditLogPage.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<List<DeadOutboxEntry>> listDeadOutbox({
    int page = 0,
    int size = 25,
  }) async {
    try {
      final res = await _dio.get<Map<String, dynamic>>(
        '/api/v1/admin/outbox/dead',
        queryParameters: {'page': page, 'size': size},
      );
      final raw = res.data?['items'] as List<dynamic>? ?? const [];
      return raw
          .map((e) => DeadOutboxEntry.fromJson(e as Map<String, dynamic>))
          .toList();
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<DlqSummary> getDlqSummary() async {
    try {
      final res = await _dio.get<Map<String, dynamic>>(
        '/api/v1/admin/outbox/dlq/summary',
      );
      return DlqSummary.fromJson(res.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  @override
  Future<void> retryDeadEvent(String eventId) async {
    try {
      await _dio.post<void>('/api/v1/admin/outbox/$eventId/retry');
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }
}

final adminApiProvider = Provider<AdminApi>((ref) {
  return DioAdminApi(ref.watch(dioProvider));
});
