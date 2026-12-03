package com.xhzb.nursing.mapper;

import com.xhzb.nursing.domain.KnowledgeBase;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** 查询护理知识库目录，版本写入由知识生命周期服务统一负责。 */
@Mapper
public interface KnowledgeBaseMapper {
    KnowledgeBase selectKnowledgeBaseById(Long id);
    List<KnowledgeBase> selectKnowledgeBaseList(KnowledgeBase filter);
}
