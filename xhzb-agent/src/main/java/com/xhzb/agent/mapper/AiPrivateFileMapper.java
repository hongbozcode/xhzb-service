package com.xhzb.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xhzb.agent.domain.AiPrivateFile;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface AiPrivateFileMapper extends BaseMapper<AiPrivateFile> {
    @Select("select * from ai_private_file where id = #{id} for update")
    AiPrivateFile selectForUpdate(@Param("id") String id);
}
