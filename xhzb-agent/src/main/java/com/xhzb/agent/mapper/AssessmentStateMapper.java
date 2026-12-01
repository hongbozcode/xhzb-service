package com.xhzb.agent.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xhzb.agent.domain.AssessmentState;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 活动运行和文件引用共用评估记录的行锁。 */
public interface AssessmentStateMapper extends BaseMapper<AssessmentState> {
    @Select("select * from health_assessment where id = #{id} for update")
    AssessmentState selectForUpdate(@Param("id") Long id);

    @Select("""
            select count(*) from health_assessment
            where id = #{id} and private_report_file_id = #{fileId}
              and (#{admin} = true or create_by = #{actor})
            """)
    int countCurrentReportReference(@Param("id") Long id, @Param("fileId") String fileId,
            @Param("actor") Long actor, @Param("admin") boolean admin);
}
