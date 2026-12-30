package com.example.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.pojo.InterviewRecord;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface InterviewRecordMapper extends BaseMapper<InterviewRecord> {
    @Select(
            "SELECT interview_suggestions FROM interview_record WHERE user_id=#{userId} AND idempotency_key=#{key}")
    String findSavedEvaluation(@Param("userId") Long userId, @Param("key") String key);
}
