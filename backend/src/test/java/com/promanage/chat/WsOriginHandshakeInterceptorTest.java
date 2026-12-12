package com.promanage.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.http.server.ServletServerHttpResponse;

class WsOriginHandshakeInterceptorTest {

    @Test
    void nativeClientWithoutOriginIsAccepted() {
        WsOriginHandshakeInterceptor interceptor = new WsOriginHandshakeInterceptor(List.of());
        assertThat(interceptor.beforeHandshake(requestWithoutOrigin(), response(), null, Map.of())).isTrue();
    }

    @Test
    void browserOriginIsRejectedWhenTheAllowlistIsEmpty() {
        WsOriginHandshakeInterceptor interceptor = new WsOriginHandshakeInterceptor(List.of());
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        ServletServerHttpResponse response = new ServletServerHttpResponse(servletResponse);
        boolean allowed = interceptor.beforeHandshake(requestWithOrigin("https://app.example"), response, null, Map.of());
        assertThat(allowed).isFalse();
        assertThat(servletResponse.getStatus()).isEqualTo(403);
    }

    @Test
    void configuredOriginIsAccepted() {
        WsOriginHandshakeInterceptor interceptor =
            new WsOriginHandshakeInterceptor(List.of("https://app.example"));
        assertThat(interceptor.beforeHandshake(
            requestWithOrigin("https://app.example"), response(), null, Map.of()
        )).isTrue();
    }

    @Test
    void wildcardSubdomainPatternIsAccepted() {
        WsOriginHandshakeInterceptor interceptor =
            new WsOriginHandshakeInterceptor(List.of("https://*.promanage.example"));
        assertThat(interceptor.beforeHandshake(
            requestWithOrigin("https://team.promanage.example"), response(), null, Map.of()
        )).isTrue();
        assertThat(interceptor.beforeHandshake(
            requestWithOrigin("https://promanage.example.evil.test"), response(), null, Map.of()
        )).isFalse();
    }

    private static org.springframework.http.server.ServerHttpRequest requestWithOrigin(String origin) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ws/chat");
        request.addHeader("Origin", origin);
        return new ServletServerHttpRequest(request);
    }

    private static org.springframework.http.server.ServerHttpRequest requestWithoutOrigin() {
        return new ServletServerHttpRequest(new MockHttpServletRequest("GET", "/ws/chat"));
    }

    private static ServletServerHttpResponse response() {
        return new ServletServerHttpResponse(new MockHttpServletResponse());
    }
}
