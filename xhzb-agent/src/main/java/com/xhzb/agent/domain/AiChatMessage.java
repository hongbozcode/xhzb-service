package com.xhzb.agent.domain;

import lombok.Data;

/** 从数据库读取的智询消息及授权依赖。 */
@Data
public class AiChatMessage {
    /** 消息顺序。 */
    private Long messageId;
    /** 关联的运行。 */
    private String runId;
    /** 对话角色。 */
    private String role;
    /** 已保存的对话正文。 */
    private String content;
    /** 实际引用的 JSON 数组。 */
    private String citationsJson;
    /** 已完成客服轮次的内部工作流状态。 */
    private String workflowStateJson;
    /** 实际权限依赖的 JSON 数组。 */
    private String dependenciesJson;
}
