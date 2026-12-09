package com.promanage.auth;

import com.promanage.user.GlobalRole;
import java.util.UUID;

public record AuthenticatedUser(
    UUID userId,
    String email,
    String fullName,
    GlobalRole globalRole
) {}
