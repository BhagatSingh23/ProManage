class UserSummary {
  final String id;
  final String email;
  final String? fullName;
  final String globalRole;
  final String status;
  final String? projectId;
  final String? projectRole;

  const UserSummary({
    required this.id,
    required this.email,
    this.fullName,
    required this.globalRole,
    required this.status,
    this.projectId,
    this.projectRole,
  });

  bool get isPm => globalRole == 'PM';

  factory UserSummary.fromJson(Map<String, dynamic> json) {
    return UserSummary(
      id: json['id'].toString(),
      email: json['email'].toString(),
      fullName: json['fullName']?.toString(),
      globalRole: json['globalRole'].toString(),
      status: json['status'].toString(),
      projectId: json['projectId']?.toString(),
      projectRole: json['projectRole']?.toString(),
    );
  }
}

class AuthTokensResponse {
  final String accessToken;
  final String refreshToken;
  final String tokenType;
  final int expiresInSeconds;
  final UserSummary user;

  const AuthTokensResponse({
    required this.accessToken,
    required this.refreshToken,
    required this.tokenType,
    required this.expiresInSeconds,
    required this.user,
  });

  factory AuthTokensResponse.fromJson(Map<String, dynamic> json) {
    return AuthTokensResponse(
      accessToken: json['accessToken'].toString(),
      refreshToken: json['refreshToken'].toString(),
      tokenType: json['tokenType'].toString(),
      expiresInSeconds: (json['expiresInSeconds'] as num).toInt(),
      user: UserSummary.fromJson(json['user'] as Map<String, dynamic>),
    );
  }
}

class ActivationResponse {
  final String message;
  final UserSummary user;

  const ActivationResponse({required this.message, required this.user});

  factory ActivationResponse.fromJson(Map<String, dynamic> json) {
    return ActivationResponse(
      message: json['message'].toString(),
      user: UserSummary.fromJson(json['user'] as Map<String, dynamic>),
    );
  }
}
