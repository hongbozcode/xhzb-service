package com.xhzb.agent.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

import java.time.LocalDateTime;

/** 只在服务端使用的私有对象登记。 */
@Data
public class AiPrivateFile {
    /** 文件引用。 */
    @TableId(type = IdType.INPUT)
    private String id;
    /** 使用场景。 */
    private String purpose;
    /** 上传操作员 ID。 */
    private Long ownerUserId;
    /** 随机私有对象键。 */
    private String objectKey;
    /** 文件 SHA-256 摘要。 */
    private String sha256;
    /** 文件字节数。 */
    private Integer byteSize;
    /** 已绑定的业务记录 ID。 */
    private Long boundId;
    /** 暂存文件有效期。 */
    private LocalDateTime expiresAt;
}
