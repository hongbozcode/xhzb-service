package com.xhzb.agent.service;

import com.xhzb.agent.domain.dto.KnowledgeRequests;
import com.xhzb.nursing.domain.KnowledgeBase;

import java.util.List;

/** 知识文件的用户态管理和受控读取。 */
public interface IKnowledgeService {
    List<KnowledgeBase> list(KnowledgeBase filter);
    KnowledgeBase detail(long id);
    long save(KnowledgeRequests.Edit input, boolean create, long actor);
    void delete(Long[] ids);
    byte[] source(long id, Long version, Integer page);
    void purgeRetiredFiles();
}
