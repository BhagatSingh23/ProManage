package com.promanage.chat;

import com.promanage.config.AppProperties;
import jakarta.websocket.server.ServerContainer;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final ChatWebSocketHandler chatWebSocketHandler;
    private final AppProperties properties;

    public WebSocketConfig(ChatWebSocketHandler chatWebSocketHandler, AppProperties properties) {
        this.chatWebSocketHandler = chatWebSocketHandler;
        this.properties = properties;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(chatWebSocketHandler, "/ws/chat")
            .addInterceptors(new WsOriginHandshakeInterceptor(
                properties.getChat().getWs().getAllowedOrigins()
            ));
    }

    @Bean
    public ServletContextInitializer webSocketContainerLimitsInitializer() {
        return servletContext -> {
            Object attr = servletContext.getAttribute("jakarta.websocket.server.ServerContainer");
            if (attr instanceof ServerContainer container) {
                int maxFrameBytes = properties.getChat().getWs().getMaxFrameBytes();
                container.setDefaultMaxTextMessageBufferSize(maxFrameBytes);
                container.setDefaultMaxBinaryMessageBufferSize(maxFrameBytes);
            }
        };
    }
}
