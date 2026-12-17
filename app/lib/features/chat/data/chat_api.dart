import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';

class ChatRoomsPage {
  final List<ChatRoomSummary> items;
  final int totalCount;
  final bool hasMore;

  const ChatRoomsPage({
    required this.items,
    required this.totalCount,
    required this.hasMore,
  });
}

class ChatApi {
  final Dio _dio;

  ChatApi(this._dio);

  Future<String> fetchWsTicket() async {
    try {
      final response = await _dio.post<Map<String, dynamic>>(
        '/api/v1/ws/ticket',
      );
      final ticket = response.data?['ticket'] as String?;
      if (ticket == null || ticket.isEmpty) {
        throw const ApiException(
          statusCode: 500,
          title: 'Invalid Ticket Response',
          detail: 'Server returned an empty WebSocket ticket.',
        );
      }
      return ticket;
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Future<ChatRoomsPage> listRoomsPage({int page = 0, int size = 50}) async {
    try {
      final response = await _dio.get<List<dynamic>>(
        '/api/v1/chats',
        queryParameters: {'page': page, 'size': size},
      );
      final raw = response.data ?? const [];
      final items = raw
          .map((e) => ChatRoomSummary.fromJson(e as Map<String, dynamic>))
          .toList();
      final totalHeader = response.headers.value('X-Total-Count');
      final hasMoreHeader = response.headers.value('X-Has-More');
      return ChatRoomsPage(
        items: items,
        totalCount: int.tryParse(totalHeader ?? '') ?? items.length,
        hasMore: hasMoreHeader?.toLowerCase() == 'true',
      );
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Future<List<ChatRoomSummary>> listRooms() async {
    try {
      final response = await _dio.get<List<dynamic>>('/api/v1/chats');
      final raw = response.data ?? const [];
      return raw
          .map((e) => ChatRoomSummary.fromJson(e as Map<String, dynamic>))
          .toList();
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Future<ChatRoomDetail> getRoom(String roomId) async {
    try {
      final response = await _dio.get<Map<String, dynamic>>(
        '/api/v1/chats/$roomId',
      );
      return ChatRoomDetail.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Future<ChatMessagePage> listMessages(
    String roomId, {
    int? beforeSeq,
    int? afterSeq,
    int limit = 50,
  }) async {
    try {
      final query = <String, dynamic>{'limit': limit};
      if (beforeSeq != null) {
        query['beforeSeq'] = beforeSeq;
      }
      if (afterSeq != null) {
        query['afterSeq'] = afterSeq;
      }
      final response = await _dio.get<Map<String, dynamic>>(
        '/api/v1/chats/$roomId/messages',
        queryParameters: query,
      );
      return ChatMessagePage.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Future<ChatMessage> sendMessage(
    String roomId, {
    required String body,
    String? replyToMessageId,
    required String clientMessageId,
    List<String>? attachmentIds,
  }) async {
    try {
      final data = <String, dynamic>{
        'body': body,
        'clientMessageId': clientMessageId,
        'replyToMessageId': ?replyToMessageId,
      };
      if (attachmentIds != null && attachmentIds.isNotEmpty) {
        data['attachmentIds'] = attachmentIds;
      }
      final response = await _dio.post<Map<String, dynamic>>(
        '/api/v1/chats/$roomId/messages',
        data: data,
      );
      return ChatMessage.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Future<ChatMessage> editMessage(
    String roomId,
    String messageId,
    String body, {
    int? expectedVersion,
  }) async {
    try {
      final response = await _dio.patch<Map<String, dynamic>>(
        '/api/v1/chats/$roomId/messages/$messageId',
        data: {'body': body, 'expectedVersion': ?expectedVersion},
      );
      return ChatMessage.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Future<ChatMessage> deleteMessage(String roomId, String messageId) async {
    try {
      final response = await _dio.delete<Map<String, dynamic>>(
        '/api/v1/chats/$roomId/messages/$messageId',
      );
      return ChatMessage.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Future<ChatMessagePage> searchMessages(
    String roomId,
    String query, {
    int? beforeSeq,
    int limit = 20,
  }) async {
    try {
      final params = <String, dynamic>{'q': query, 'limit': limit};
      if (beforeSeq != null) params['beforeSeq'] = beforeSeq;
      final response = await _dio.get<Map<String, dynamic>>(
        '/api/v1/chats/$roomId/messages/search',
        queryParameters: params,
      );
      return ChatMessagePage.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Future<PresignedUpload> presignAttachment(
    String roomId, {
    required String fileName,
    required String contentType,
    required int sizeBytes,
  }) async {
    try {
      final response = await _dio.post<Map<String, dynamic>>(
        '/api/v1/chats/$roomId/attachments/presign',
        data: {
          'fileName': fileName,
          'contentType': contentType,
          'sizeBytes': sizeBytes,
        },
      );
      return PresignedUpload.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Future<void> uploadBytesToPresignedUrl(
    String uploadUrl,
    List<int> bytes,
    String contentType, {
    void Function(int sent, int total)? onProgress,
  }) async {
    // A plain client for the storage server. Time limits make a dead or blocked
    // upload fail with a clear error instead of spinning for ever.
    final plainDio = Dio(
      BaseOptions(
        connectTimeout: const Duration(seconds: 10),
        sendTimeout: const Duration(seconds: 60),
        receiveTimeout: const Duration(seconds: 30),
      ),
    );
    try {
      await plainDio.put<void>(
        uploadUrl,
        data: Stream.fromIterable([bytes]),
        options: Options(
          headers: {
            Headers.contentTypeHeader: contentType,
            Headers.contentLengthHeader: bytes.length,
          },
        ),
        onSendProgress: onProgress,
      );
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    } finally {
      plainDio.close();
    }
  }

  Future<ReadCursorResult> updateReadCursor(
    String roomId,
    String lastReadMessageId,
  ) async {
    try {
      final response = await _dio.post<Map<String, dynamic>>(
        '/api/v1/chats/$roomId/read',
        data: {'lastReadMessageId': lastReadMessageId},
      );
      return ReadCursorResult.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }
}

final chatApiProvider = Provider<ChatApi>((ref) {
  return ChatApi(ref.watch(dioProvider));
});
