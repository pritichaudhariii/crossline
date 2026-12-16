package dev.crossline.web;

import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Checks the login token on STOMP CONNECT; a browser cannot set headers on the WebSocket handshake.
 * Clients may only subscribe to quotes and to their own alerts, and may not send anything.
 */
@Component
class StompAuthentication implements ChannelInterceptor {
    private final JwtDecoder tokens;

    StompAuthentication(JwtDecoder tokens) {
        this.tokens = tokens;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor stomp = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (stomp == null || stomp.getCommand() == null) return message; // heartbeat
        StompCommand command = stomp.getCommand();
        switch (command) {
            case CONNECT, STOMP -> stomp.setUser(new JwtAuthenticationToken(decode(stomp)));
            case SUBSCRIBE -> {
                String destination = stomp.getDestination();
                boolean allowed = destination != null
                        && (destination.equals("/user/queue/alerts") || destination.matches("/topic/quotes/[A-Z.]{1,8}"));
                if (stomp.getUser() == null || !allowed) throw new BadCredentialsException("not allowed: " + destination);
            }
            case SEND -> throw new BadCredentialsException("this connection is read-only");
            default -> { }
        }
        return message;
    }

    private Jwt decode(StompHeaderAccessor stomp) {
        String header = stomp.getFirstNativeHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) throw new BadCredentialsException("token missing");
        try {
            return tokens.decode(header.substring("Bearer ".length()));
        } catch (JwtException e) {
            throw new BadCredentialsException("token rejected", e);
        }
    }
}
