import 'dart:math';

enum ChatRoomType {
  team,
  leadership;

  static ChatRoomType fromApi(String? value) {
    return value == 'LEADERSHIP' ? ChatRoomType.leadership : ChatRoomType.team;
  }
}

enum ChatRoomStatus {
  active,
  readOnly;

  static ChatRoomStatus fromApi(String? value) {
    return value == 'READ_ONLY'
        ? ChatRoomStatus.readOnly
        : ChatRoomStatus.active;
  }
}

enum MessageDeliveryStatus { sending, sent, failed }

class ChatReplyPreview {
  final String messageId;
  final int seq;
  final String senderType;
  final String? senderUserId;
  final String? senderName;
  final String body;

  const ChatReplyPreview({
    required this.messageId,
    required this.seq,
    required this.senderType,
    this.senderUserId,
    this.senderName,
    required this.body,
  });

  factory ChatReplyPreview.fromJson(Map<String, dynamic> json) {
    return ChatReplyPreview(
      messageId: json['messageId'] as String,
      seq: (json['seq'] as num).toInt(),
      senderType: json['senderType'] as String? ?? 'USER',
      senderUserId: json['senderUserId'] as String?,
      senderName: json['senderName'] as String?,
      body: json['body'] as String? ?? '',
    );
  }
}

class ChatGithubMetadata {
  final String? repoFullName;
  final String? eventName;
  final String? branch;
  final String? tag;
  final int? prNumber;
  final String? prTitle;
  final String? url;
  final String? actorLogin;
  final String? actorName;
  final String? deliveryId;

  const ChatGithubMetadata({
    this.repoFullName,
    this.eventName,
    this.branch,
    this.tag,
    this.prNumber,
    this.prTitle,
    this.url,
    this.actorLogin,
    this.actorName,
    this.deliveryId,
  });

  bool get hasSafeLink =>
      url != null && url!.startsWith('https://github.com/');

  factory ChatGithubMetadata.fromJson(Map<String, dynamic> json) {
    return ChatGithubMetadata(
      repoFullName: json['repoFullName']?.toString(),
      eventName: json['eventName']?.toString(),
      branch: json['branch']?.toString(),
      tag: json['tag']?.toString(),
      prNumber: (json['prNumber'] as num?)?.toInt(),
      prTitle: json['prTitle']?.toString(),
      url: json['url']?.toString(),
      actorLogin: json['actorLogin']?.toString(),
      actorName: json['actorName']?.toString(),
      deliveryId: json['deliveryId']?.toString(),
    );
  }
}

class ChatAttachment {
  final String attachmentId;
  final String fileName;
  final String contentType;
  final int sizeBytes;
  final String? downloadUrl;

  const ChatAttachment({
    required this.attachmentId,
    required this.fileName,
    required this.contentType,
    required this.sizeBytes,
    this.downloadUrl,
  });

  bool get isImage => contentType.startsWith('image/');

  factory ChatAttachment.fromJson(Map<String, dynamic> json) {
    return ChatAttachment(
      attachmentId: json['attachmentId'] as String,
      fileName: json['fileName'] as String? ?? 'attachment',
      contentType: json['contentType'] as String? ?? 'application/octet-stream',
      sizeBytes: (json['sizeBytes'] as num?)?.toInt() ?? 0,
      downloadUrl: json['downloadUrl'] as String?,
    );
  }
}

class PresignedUpload {
  final String attachmentId;
  final String objectKey;
  final String uploadUrl;
  final String contentType;
  final int maxFileBytes;
  final DateTime expiresAt;

  const PresignedUpload({
    required this.attachmentId,
    required this.objectKey,
    required this.uploadUrl,
    required this.contentType,
    required this.maxFileBytes,
    required this.expiresAt,
  });

  factory PresignedUpload.fromJson(Map<String, dynamic> json) {
    return PresignedUpload(
      attachmentId: json['attachmentId'] as String,
      objectKey: json['objectKey'] as String,
      uploadUrl: json['uploadUrl'] as String,
      contentType: json['contentType'] as String,
      maxFileBytes: (json['maxFileBytes'] as num?)?.toInt() ?? 10485760,
      expiresAt: DateTime.parse(json['expiresAt'] as String),
    );
  }
}

class ChatMessage {
  final String messageId;
  final String? clientMessageId;
  final String roomId;
  final int seq;
  final String senderType;
  final String? senderUserId;
  final String? senderName;
  final String? senderSnapshotName;
  final String? systemEventType;
  final String body;
  final ChatReplyPreview? replyTo;
  final ChatGithubMetadata? github;
  final List<ChatAttachment> attachments;
  final DateTime createdAt;
  final DateTime? editedAt;
  final int version;
  final DateTime? deletedAt;
  final bool isOptimistic;
  final MessageDeliveryStatus deliveryStatus;

  const ChatMessage({
    required this.messageId,
    this.clientMessageId,
    required this.roomId,
    required this.seq,
    required this.senderType,
    this.senderUserId,
    this.senderName,
    this.senderSnapshotName,
    this.systemEventType,
    required this.body,
    this.replyTo,
    this.github,
    this.attachments = const [],
    required this.createdAt,
    this.editedAt,
    this.version = 0,
    this.deletedAt,
    this.isOptimistic = false,
    this.deliveryStatus = MessageDeliveryStatus.sent,
  });

  bool get isSystem => senderType == 'SYSTEM';

  bool get isGithub => senderType == 'GITHUB';

  bool get isDeleted => deletedAt != null;

  bool get isEdited => editedAt != null && deletedAt == null;

  String get displaySender =>
      senderName ?? senderSnapshotName ?? (isSystem ? 'System' : 'Member');

  ChatMessage copyWith({
    String? messageId,
    String? clientMessageId,
    int? seq,
    String? body,
    List<ChatAttachment>? attachments,
    DateTime? editedAt,
    int? version,
    DateTime? deletedAt,
    bool? isOptimistic,
    MessageDeliveryStatus? deliveryStatus,
  }) {
    return ChatMessage(
      messageId: messageId ?? this.messageId,
      clientMessageId: clientMessageId ?? this.clientMessageId,
      roomId: roomId,
      seq: seq ?? this.seq,
      senderType: senderType,
      senderUserId: senderUserId,
      senderName: senderName,
      senderSnapshotName: senderSnapshotName,
      systemEventType: systemEventType,
      body: body ?? this.body,
      replyTo: replyTo,
      github: github,
      attachments: attachments ?? this.attachments,
      createdAt: createdAt,
      editedAt: editedAt ?? this.editedAt,
      version: version ?? this.version,
      deletedAt: deletedAt ?? this.deletedAt,
      isOptimistic: isOptimistic ?? this.isOptimistic,
      deliveryStatus: deliveryStatus ?? this.deliveryStatus,
    );
  }

  factory ChatMessage.fromJson(Map<String, dynamic> json) {
    final rawAtt = json['attachments'] as List<dynamic>? ?? const [];
    return ChatMessage(
      messageId: json['messageId'] as String,
      clientMessageId: json['clientMessageId'] as String?,
      roomId: json['roomId'] as String,
      seq: (json['seq'] as num).toInt(),
      senderType: json['senderType'] as String? ?? 'USER',
      senderUserId: json['senderUserId'] as String?,
      senderName: json['senderName'] as String?,
      senderSnapshotName: json['senderSnapshotName'] as String?,
      systemEventType: json['systemEventType'] as String?,
      body: json['body'] as String? ?? '',
      replyTo: json['replyTo'] is Map<String, dynamic>
          ? ChatReplyPreview.fromJson(json['replyTo'] as Map<String, dynamic>)
          : null,
      github: json['github'] is Map<String, dynamic>
          ? ChatGithubMetadata.fromJson(json['github'] as Map<String, dynamic>)
          : null,
      attachments: rawAtt
          .map((e) => ChatAttachment.fromJson(e as Map<String, dynamic>))
          .toList(),
      createdAt: DateTime.parse(json['createdAt'] as String),
      editedAt: json['editedAt'] != null
          ? DateTime.parse(json['editedAt'] as String)
          : null,
      version: (json['version'] as num?)?.toInt() ?? 0,
      deletedAt: json['deletedAt'] != null
          ? DateTime.parse(json['deletedAt'] as String)
          : null,
      isOptimistic: false,
      deliveryStatus: MessageDeliveryStatus.sent,
    );
  }
}

class ChatRoomSummary {
  final String id;
  final String projectId;
  final String? teamId;
  final ChatRoomType roomType;
  final String name;
  final ChatRoomStatus status;
  final int memberCount;
  final int latestSeq;
  final int lastReadSeq;
  final int unreadCount;
  final ChatMessage? lastMessage;
  final DateTime updatedAt;

  const ChatRoomSummary({
    required this.id,
    required this.projectId,
    this.teamId,
    required this.roomType,
    required this.name,
    required this.status,
    required this.memberCount,
    required this.latestSeq,
    required this.lastReadSeq,
    required this.unreadCount,
    this.lastMessage,
    required this.updatedAt,
  });

  bool get isReadOnly => status == ChatRoomStatus.readOnly;

  ChatRoomSummary copyWith({
    ChatRoomStatus? status,
    int? memberCount,
    int? latestSeq,
    int? lastReadSeq,
    int? unreadCount,
    ChatMessage? lastMessage,
    DateTime? updatedAt,
  }) {
    return ChatRoomSummary(
      id: id,
      projectId: projectId,
      teamId: teamId,
      roomType: roomType,
      name: name,
      status: status ?? this.status,
      memberCount: memberCount ?? this.memberCount,
      latestSeq: latestSeq ?? this.latestSeq,
      lastReadSeq: lastReadSeq ?? this.lastReadSeq,
      unreadCount: unreadCount ?? this.unreadCount,
      lastMessage: lastMessage ?? this.lastMessage,
      updatedAt: updatedAt ?? this.updatedAt,
    );
  }

  factory ChatRoomSummary.fromJson(Map<String, dynamic> json) {
    return ChatRoomSummary(
      id: json['id'] as String,
      projectId: json['projectId'] as String,
      teamId: json['teamId'] as String?,
      roomType: ChatRoomType.fromApi(json['roomType'] as String?),
      name: json['name'] as String,
      status: ChatRoomStatus.fromApi(json['status'] as String?),
      memberCount: (json['memberCount'] as num?)?.toInt() ?? 0,
      latestSeq: (json['latestSeq'] as num?)?.toInt() ?? 0,
      lastReadSeq: (json['lastReadSeq'] as num?)?.toInt() ?? 0,
      unreadCount: (json['unreadCount'] as num?)?.toInt() ?? 0,
      lastMessage: json['lastMessage'] is Map<String, dynamic>
          ? ChatMessage.fromJson(json['lastMessage'] as Map<String, dynamic>)
          : null,
      updatedAt: DateTime.parse(json['updatedAt'] as String),
    );
  }
}

class ChatMember {
  final String userId;
  final String fullName;
  final String email;
  final String globalRole;
  final DateTime joinedAt;

  const ChatMember({
    required this.userId,
    required this.fullName,
    required this.email,
    required this.globalRole,
    required this.joinedAt,
  });

  factory ChatMember.fromJson(Map<String, dynamic> json) {
    return ChatMember(
      userId: json['userId'] as String,
      fullName: json['fullName'] as String? ?? '',
      email: json['email'] as String? ?? '',
      globalRole: json['globalRole'] as String? ?? 'EMPLOYEE',
      joinedAt: DateTime.parse(json['joinedAt'] as String),
    );
  }
}

class ChatRoomDetail {
  final String id;
  final String projectId;
  final String? teamId;
  final ChatRoomType roomType;
  final String name;
  final ChatRoomStatus status;
  final int latestSeq;
  final int lastReadSeq;
  final int unreadCount;
  final List<ChatMember> members;
  final DateTime createdAt;
  final DateTime updatedAt;

  const ChatRoomDetail({
    required this.id,
    required this.projectId,
    this.teamId,
    required this.roomType,
    required this.name,
    required this.status,
    required this.latestSeq,
    required this.lastReadSeq,
    required this.unreadCount,
    required this.members,
    required this.createdAt,
    required this.updatedAt,
  });

  bool get isReadOnly => status == ChatRoomStatus.readOnly;

  factory ChatRoomDetail.fromJson(Map<String, dynamic> json) {
    final rawMembers = json['members'] as List<dynamic>? ?? const [];
    return ChatRoomDetail(
      id: json['id'] as String,
      projectId: json['projectId'] as String,
      teamId: json['teamId'] as String?,
      roomType: ChatRoomType.fromApi(json['roomType'] as String?),
      name: json['name'] as String,
      status: ChatRoomStatus.fromApi(json['status'] as String?),
      latestSeq: (json['latestSeq'] as num?)?.toInt() ?? 0,
      lastReadSeq: (json['lastReadSeq'] as num?)?.toInt() ?? 0,
      unreadCount: (json['unreadCount'] as num?)?.toInt() ?? 0,
      members: rawMembers
          .map((e) => ChatMember.fromJson(e as Map<String, dynamic>))
          .toList(),
      createdAt: DateTime.parse(json['createdAt'] as String),
      updatedAt: DateTime.parse(json['updatedAt'] as String),
    );
  }
}

class ChatMessagePage {
  final String roomId;
  final List<ChatMessage> items;
  final int latestSeq;
  final int? oldestSeq;
  final int? newestSeq;
  final bool hasMore;

  const ChatMessagePage({
    required this.roomId,
    required this.items,
    required this.latestSeq,
    this.oldestSeq,
    this.newestSeq,
    required this.hasMore,
  });

  factory ChatMessagePage.fromJson(Map<String, dynamic> json) {
    final rawItems = json['items'] as List<dynamic>? ?? const [];
    return ChatMessagePage(
      roomId: json['roomId'] as String,
      items: rawItems
          .map((e) => ChatMessage.fromJson(e as Map<String, dynamic>))
          .toList(),
      latestSeq: (json['latestSeq'] as num?)?.toInt() ?? 0,
      oldestSeq: (json['oldestSeq'] as num?)?.toInt(),
      newestSeq: (json['newestSeq'] as num?)?.toInt(),
      hasMore: json['hasMore'] as bool? ?? false,
    );
  }
}

class ReadCursorResult {
  final String roomId;
  final String lastReadMessageId;
  final int lastReadSeq;
  final int unreadCount;

  const ReadCursorResult({
    required this.roomId,
    required this.lastReadMessageId,
    required this.lastReadSeq,
    required this.unreadCount,
  });

  factory ReadCursorResult.fromJson(Map<String, dynamic> json) {
    return ReadCursorResult(
      roomId: json['roomId'] as String,
      lastReadMessageId: json['lastReadMessageId'] as String,
      lastReadSeq: (json['lastReadSeq'] as num).toInt(),
      unreadCount: (json['unreadCount'] as num).toInt(),
    );
  }
}

String generateUuidV4([Random? random]) {
  final rng = random ?? Random.secure();
  final bytes = List<int>.generate(16, (_) => rng.nextInt(256));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  final hex = bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();
  return '${hex.substring(0, 8)}-${hex.substring(8, 12)}-'
      '${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}';
}
