package com.healthassistant.security;

import jakarta.servlet.http.HttpServletRequest;

final class RequestPaths {

    private RequestPaths() {
    }

    /**
     * Path as the dispatcher sees it: decoded, normalized and without path parameters. Deciding on the raw URI
     * would let "/%6dcp" or "/mcp;x" reach the "/mcp" handler without authentication.
     */
    static String effectivePath(HttpServletRequest request) {
        var pathInfo = request.getPathInfo();
        return pathInfo == null ? request.getServletPath() : request.getServletPath() + pathInfo;
    }

    static boolean isMcp(String path) {
        return "/mcp".equals(path) || "/sse".equals(path);
    }
}
