package com.promanage.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.promanage.common.error.ApiException;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class GithubWebhookBodyReaderTest {

    private final GithubWebhookBodyReader reader = new GithubWebhookBodyReader();

    @Test
    void readsABodyUnderTheLimit() throws Exception {
        byte[] body = "{\"zen\":\"hello\"}".getBytes(StandardCharsets.UTF_8);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getContentLengthLong()).thenReturn((long) body.length);
        when(request.getInputStream()).thenReturn(servletStream(body));

        assertThat(reader.read(request, body.length)).isEqualTo(body);
    }

    private static ServletInputStream servletStream(byte[] data) {
        ByteArrayInputStream delegate = new ByteArrayInputStream(data);
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return delegate.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener readListener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public int read() throws IOException {
                return delegate.read();
            }
        };
    }

    @Test
    void rejectsADeclaredOversizedBodyBeforeReading() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getContentLengthLong()).thenReturn(5000L);

        assertThatThrownBy(() -> reader.read(request, 4096))
            .isInstanceOfSatisfying(ApiException.class, ex ->
                assertThat(ex.getStatus().value()).isEqualTo(413)
            );
    }

    @Test
    void rejectsAChunkedOversizedBodyWithoutContentLength() throws Exception {
        byte[] oversized = new byte[5000];
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getContentLengthLong()).thenReturn(-1L);
        when(request.getInputStream()).thenReturn(servletStream(oversized));

        assertThatThrownBy(() -> reader.read(request, 4096))
            .isInstanceOfSatisfying(ApiException.class, ex ->
                assertThat(ex.getStatus().value()).isEqualTo(413)
            );
    }
}
