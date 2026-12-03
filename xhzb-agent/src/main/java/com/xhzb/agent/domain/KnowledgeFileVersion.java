package com.xhzb.agent.domain;

import lombok.Data;

/** 业务文档与不可变源文件的关联。 */
@Data
public class KnowledgeFileVersion {
    /** 知识记录 ID。 */
    private Long knowledgeId;
    /** 递增的文件版本。 */
    private Long sourceVersion;
    /** 已绑定的私有文件登记 ID。 */
    private String fileId;
    /** 迁移前的 OSS 引用，仅服务端读取。 */
    private String legacyUrl;
    /** 可以清理对象的时间。 */
    private Long retireAt;
    /** 原文已清理时间。 */
    private Long purgedAt;
}
