package com.promanage.auth;

public interface LoginRateLimiter {

    void checkAndConsume(String clientIp, String email);
}
