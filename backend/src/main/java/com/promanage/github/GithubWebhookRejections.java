package com.promanage.github;

import com.promanage.common.error.ApiException;

/** One uniform rejection for unknown, disabled and bad-signature webhook requests. */
public final class GithubWebhookRejections {

    private GithubWebhookRejections() {}

    public static ApiException unauthorized() {
        return ApiException.unauthorized(
            "webhook-signature-invalid",
            "Unauthorized",
            "Webhook signature verification failed."
        );
    }
}
