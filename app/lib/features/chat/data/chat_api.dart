import 'package:dio/dio.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:promanage_app/core/network/api_exception.dart';
import 'package:promanage_app/core/network/dio_client.dart';
import 'package:promanage_app/features/chat/data/chat_models.dart';

class ChatApi {
  final Dio _dio;

  ChatApi(this._dio);

  Future<String> fetchWsTicket() async {
    try {
      final response = await _dio.post<Map<String, dynamic>>('/api/v1/ws/ticket');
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
  }) async {
    try {
      final response = await _dio.post<Map<String, dynamic>>(
        '/api/v1/chats/$roomId/messages',
        data: {
          'body': body,
          'clientMessageId': clientMessageId,
          'replyToMessageId': ?replyToMessageId,
        },
      );
      return ChatMessage.fromJson(response.data!);
    } on DioException catch (e) {
      throw ApiException.fromDioException(e);
    }
  }

  Future<ReadCursorResult> updateReadCursor(
    String roomId,
    String lastReadMessageId,
  ) async {
    try {
      final response = await _dio.put<Map<String, dynamic>>(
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
