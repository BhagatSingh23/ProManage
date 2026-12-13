package com.promanage.common.outbox;

public final class OutboxEventType {

    public static final String USER_ACTIVATION_EMAIL = "USER_ACTIVATION_EMAIL";
    public static final String PASSWORD_RESET_EMAIL = "PASSWORD_RESET_EMAIL";
    public static final String PROJECT_CREATED = "PROJECT_CREATED";
    public static final String USER_ACTIVATED = "USER_ACTIVATED";
    public static final String USER_SUSPENDED = "USER_SUSPENDED";
    public static final String USER_REACTIVATED = "USER_REACTIVATED";

    // Phase 2: Employees, Teams, Memberships & PM Transfer
    public static final String EMPLOYEE_CREATED = "EMPLOYEE_CREATED";
    public static final String EMPLOYEE_UPDATED = "EMPLOYEE_UPDATED";
    public static final String EMPLOYEE_LEFT = "EMPLOYEE_LEFT";
    public static final String TEAM_CREATED = "TEAM_CREATED";
    public static final String TEAM_RENAMED = "TEAM_RENAMED";
    public static final String TEAM_ARCHIVED = "TEAM_ARCHIVED";
    public static final String TEAM_DELETED = "TEAM_DELETED";
    public static final String TEAM_MEMBER_ADDED = "TEAM_MEMBER_ADDED";
    public static final String TEAM_MEMBER_ROLE_CHANGED = "TEAM_MEMBER_ROLE_CHANGED";
    public static final String TEAM_MEMBER_REMOVED = "TEAM_MEMBER_REMOVED";
    public static final String TEAM_MEMBER_TRANSFERRED = "TEAM_MEMBER_TRANSFERRED";
    public static final String TEAM_LEAD_CHANGED = "TEAM_LEAD_CHANGED";
    public static final String PM_TRANSFERRED = "PM_TRANSFERRED";

    // Phase 3: Chat
    public static final String CHAT_SYSTEM_MESSAGE = "CHAT_SYSTEM_MESSAGE";
    public static final String CHAT_MESSAGE_SENT = "CHAT_MESSAGE_SENT";

    // Phase 4: GitHub
    public static final String GITHUB_DELIVERY_RECEIVED = "GITHUB_DELIVERY_RECEIVED";
    public static final String GITHUB_TEAM_DELIVERY = "GITHUB_TEAM_DELIVERY";

    // Phase 5: Tasks
    public static final String TASK_CREATED = "TASK_CREATED";
    public static final String TASK_ASSIGNED = "TASK_ASSIGNED";
    public static final String TASK_STATUS_CHANGED = "TASK_STATUS_CHANGED";

    private OutboxEventType() {}
}
