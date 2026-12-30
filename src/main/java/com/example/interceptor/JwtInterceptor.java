package com.example.interceptor;

import com.example.utils.JwtUtil;

import io.jsonwebtoken.JwtException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Slf4j
@Component
@RequiredArgsConstructor
public class JwtInterceptor implements HandlerInterceptor {
    private final JwtUtil jwtUtil;

    @Override
    public boolean preHandle(
            HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        // 登录路径豁免统一由 WebMvcConfig 配置。
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            response.setStatus(401);
            response.getWriter().write("未登录，请先登录！");
            return false;
        }
        try {
            long userId = jwtUtil.getUserIdFromToken(header.substring(7).trim());
            request.setAttribute("userId", userId);
            return true;
        } catch (JwtException | IllegalArgumentException invalid) {
            log.warn("Token 校验失败");
            response.setStatus(401);
            response.getWriter().write("Token 无效或已过期，请重新登录！");
            return false;
        }
    }
}
