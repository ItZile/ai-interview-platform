package com.example.service;

import com.example.mapper.UserMapper;
import com.example.pojo.User;

import org.springframework.stereotype.Service;

@Service
public class UserService {
    private final UserMapper userMapper;

    public UserService(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    public User getUserById(long id) {
        return userMapper.selectById(id);
    }
}
