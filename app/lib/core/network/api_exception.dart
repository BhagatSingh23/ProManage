import 'package:dio/dio.dart';

class ApiException implements Exception {
  final int? statusCode;
  final String title;
  final String detail;
  final String? problemType;
  final String? correlationId;
  final Map<String, String> fieldErrors;

  const ApiException({
    this.statusCode,
    required this.title,
    required this.detail,
    this.problemType,
    this.correlationId,
    this.fieldErrors = const {},
  });

  factory ApiException.fromDioException(DioException err) {
    final response = err.response;
    final data = response?.data;
    if (data is Map<String, dynamic>) {
      final rawErrors = data['errors'];
      final parsedErrors = <String, String>{};
      if (rawErrors is Map) {
        for (final entry in rawErrors.entries) {
          parsedErrors[entry.key.toString()] = entry.value.toString();
        }
      }
      return ApiException(
        statusCode: response?.statusCode,
        title: data['title']?.toString() ?? 'Request Failed',
        detail: data['detail']?.toString() ??
            err.message ??
            'An unexpected error occurred.',
        problemType: data['type']?.toString(),
        correlationId: data['correlationId']?.toString(),
        fieldErrors: parsedErrors,
      );
    }

    if (err.type == DioExceptionType.connectionTimeout ||
        err.type == DioExceptionType.receiveTimeout ||
        err.type == DioExceptionType.connectionError) {
      return const ApiException(
        title: 'Connection Error',
        detail: 'Unable to reach the ProManage server. Check your network and server URL.',
      );
    }

    return ApiException(
      statusCode: response?.statusCode,
      title: 'Request Failed',
      detail: err.message ?? 'An unexpected error occurred.',
    );
  }

  String get displayMessage {
    if (fieldErrors.isNotEmpty) {
      final first = fieldErrors.entries.first;
      return '$detail (${first.key}: ${first.value})';
    }
    return detail;
  }

  @override
  String toString() => 'ApiException($statusCode, $title): $detail';
}
