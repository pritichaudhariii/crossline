package dev.crossline.web;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.function.Supplier;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

/**
 * Lets a scraper on the same host or private network read the metrics. Requests that came through the
 * reverse proxy carry the visitor's address (server.forward-headers-strategy) and are turned away.
 */
final class LocalNetworkOnly implements AuthorizationManager<RequestAuthorizationContext> {

    @Override
    public AuthorizationDecision authorize(Supplier<? extends Authentication> user, RequestAuthorizationContext context) {
        try {
            InetAddress from = InetAddress.getByName(context.getRequest().getRemoteAddr());
            return new AuthorizationDecision(from.isLoopbackAddress() || from.isSiteLocalAddress());
        } catch (UnknownHostException e) {
            return new AuthorizationDecision(false);
        }
    }
}
