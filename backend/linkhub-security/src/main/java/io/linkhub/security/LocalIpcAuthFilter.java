package io.linkhub.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Enforces strict localhost Origin verification and X-LinkHub-Token authentication
 * on all API requests to prevent DNS rebinding and cross-origin local hijacking.
 */
@Component
public class LocalIpcAuthFilter implements Filter {

    public static final String TOKEN_HEADER = "X-LinkHub-Token";
    private static final Set<String> ALLOWED_ORIGIN_PREFIXES = Set.of(
            "http://localhost",
            "http://127.0.0.1",
            "https://localhost",
            "tauri://localhost",
            "http://tauri.localhost",
            "https://tauri.localhost"
    );

    private final IpcSessionTokenService tokenService;

    public LocalIpcAuthFilter(IpcSessionTokenService tokenService) {
        this.tokenService = tokenService;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse res = (HttpServletResponse) response;

        String origin = req.getHeader("Origin");
        if (origin != null && !isAllowedOrigin(origin)) {
            res.setStatus(HttpServletResponse.SC_FORBIDDEN);
            res.setContentType("application/json");
            res.getWriter().write("{\"success\":false,\"code\":\"FORBIDDEN_ORIGIN\",\"message\":\"Origin not permitted\"}");
            return;
        }

        if (origin != null) {
            res.setHeader("Access-Control-Allow-Origin", origin);
            res.setHeader("Access-Control-Allow-Credentials", "true");
            res.setHeader("Access-Control-Allow-Methods", "GET,POST,PUT,DELETE,PATCH,OPTIONS");
            res.setHeader("Access-Control-Allow-Headers", "Content-Type,X-LinkHub-Token,Authorization");
        }

        if ("OPTIONS".equalsIgnoreCase(req.getMethod())) {
            res.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }

        String path = req.getRequestURI();
        if (!path.startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }

        if ("/api/v1/system/health".equals(path) || "/api/v1/system/dev-bootstrap".equals(path)) {
            chain.doFilter(request, response);
            return;
        }

        String token = req.getHeader(TOKEN_HEADER);
        if (token == null || token.isBlank()) {
            token = req.getParameter("token");
        }
        if (!tokenService.verify(token)) {
            res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            res.setContentType("application/json");
            res.getWriter().write("{\"success\":false,\"code\":\"UNAUTHORIZED\",\"message\":\"Invalid or missing LinkHub IPC session token\"}");
            return;
        }

        chain.doFilter(request, response);
    }

    public static boolean isAllowedOrigin(String origin) {
        for (String prefix : ALLOWED_ORIGIN_PREFIXES) {
            if (origin.equals(prefix) || origin.startsWith(prefix + ":")) {
                return true;
            }
        }
        return false;
    }
}
