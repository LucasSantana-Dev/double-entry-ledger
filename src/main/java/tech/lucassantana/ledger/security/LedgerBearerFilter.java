package tech.lucassantana.ledger.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

final class LedgerBearerFilter extends OncePerRequestFilter {

    private static final Pattern AUTHORIZATION = Pattern.compile("Bearer ([A-Za-z0-9_-]{43})",
            Pattern.CASE_INSENSITIVE);

    private final LedgerIdentity identities;

    LedgerBearerFilter(LedgerIdentity identities) {
        this.identities = identities;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        var headers = request.getHeaders(HttpHeaders.AUTHORIZATION);
        if (headers.hasMoreElements()) {
            var value = AUTHORIZATION.matcher(headers.nextElement());
            if (!headers.hasMoreElements() && value.matches()) {
                identities.authenticate(value.group(1)).ifPresent(session -> {
                    var context = SecurityContextHolder.createEmptyContext();
                    context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                            session, null, List.of()));
                    SecurityContextHolder.setContext(context);
                });
            }
        }
        chain.doFilter(request, response);
    }
}
