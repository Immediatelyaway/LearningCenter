package io.lingua.workspace.auth;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.annotation.TableName;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface UserMapper extends BaseMapper<UserMapper.Account> {
    @Select("""
            SELECT id,username,email,password_hash,nickname FROM sys_user
            WHERE (email=#{identifier} OR username=#{identifier}) AND status='ACTIVE'
            """)
    Account activeAccount(String identifier);

    @TableName("sys_user")
    record Account(Long id, String username, String email, String passwordHash, String nickname) {}
}
