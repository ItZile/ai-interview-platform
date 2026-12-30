package com.example.controller;

import com.example.pojo.User;
import com.example.service.UserService;
import com.example.utils.JwtUtil;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.Assert;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/user")
public class UserController {
    private final UserService userService;

    private final JwtUtil jwtUtil;
    private final String demoPassword;

    public UserController(
            UserService userService,
            JwtUtil jwtUtil,
            @Value("${DEMO_LOGIN_PASSWORD}") String demoPassword) {
        Assert.hasText(demoPassword, "DEMO_LOGIN_PASSWORD must not be blank");
        this.jwtUtil = jwtUtil;
        this.demoPassword = demoPassword;
        this.userService = userService;
    }

    @GetMapping("/user/{id}")
    public User getUser(@PathVariable Long id) {
        return userService.getUserById(id);
    }

    @PostMapping("/login")
    public String login(@RequestParam String username, @RequestParam String password) {
        // 演示账号固定对应用户 1。
        if ("admin".equals(username) && demoPassword.equals(password)) {
            String token = jwtUtil.generateToken(1L, username);
            return "登陆成功，Token:" + token;
        }
        return "用户名或密码错误";
    }
}
