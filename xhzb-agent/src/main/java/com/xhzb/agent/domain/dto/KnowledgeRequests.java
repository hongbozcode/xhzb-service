package com.xhzb.agent.domain.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** 知识管理、Worker 及客服检索的输入契约。 */
public final class KnowledgeRequests {
    public static final String ID = "[A-Za-z0-9][A-Za-z0-9_-]{0,127}";
    public static final String UUID = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    public static final String NUMBER = "[1-9][0-9]{0,18}";
    public static final String SHA256 = "[0-9a-f]{64}";

    private KnowledgeRequests() {}

    /** 表单只接受显示字段和暂存上传 ID。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Edit {
        /** 编辑时的知识记录 ID。 */
        private Long id;
        /** 知识标题。 */
        @Size(max = 255)
        private String title;
        /** 分类编号。 */
        @Min(0) @Max(4294967295L)
        private Long category;
        /** 标签。 */
        @Size(max = 255)
        private String tags;
        /** 启用状态。 */
        @Min(0) @Max(1)
        private Integer status;
        /** 显示优先级。 */
        @Min(1) @Max(5)
        private Integer priority;
        /** 业务备注。 */
        @Size(max = 4000)
        private String remark;
        /** 已暂存的私有 PDF。 */
        @Pattern(regexp = UUID)
        private String uploadId;
    }

    /** 客户端为一次手动操作生成请求键。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Parse {
        /** 解析提交的幂等键。 */
        @NotBlank @Pattern(regexp = ID)
        private String requestId;
    }

    /** Worker 声明身份和支持的流水线版本。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Claim {
        /** 协议版本。 */
        @NotNull @Min(1) @Max(1)
        private Integer schemaVersion;
        /** Worker 实例标识。 */
        @NotBlank @Pattern(regexp = ID)
        private String workerId;
        /** 可执行的流水线版本。 */
        @Pattern(regexp = ID)
        private String pipelineVersion;
    }

    /** 续租同步阶段并固定本次尝试。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Heartbeat {
        /** 协议版本。 */
        @NotNull @Min(1) @Max(1)
        private Integer schemaVersion;
        /** 当前尝试 ID。 */
        @NotBlank @Pattern(regexp = UUID)
        private String attemptId;
        /** 当前执行阶段。 */
        @NotBlank @Pattern(regexp = "downloading|parsing|embedding|indexing|verifying|cleaning")
        private String stage;
    }

    /** Worker 读回两个向量字段后提供清单。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Manifest {
        /** 本次构建 ID。 */
        @NotBlank @Pattern(regexp = UUID)
        private String buildId;
        /** 已读回切片数。 */
        @NotNull @Positive
        private Integer chunkCount;
        /** 已读回数据的清单摘要。 */
        @NotBlank @Pattern(regexp = SHA256)
        private String manifestSha256;
    }

    /** 失败只接受固定错误码和重试标记。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Failure {
        /** 受控错误码。 */
        @NotBlank @Pattern(regexp = ID)
        private String code;
        /** 受控错误消息。 */
        @Size(max = 200)
        private String message;
        /** 是否适合自动重试。 */
        @NotNull
        private Boolean retryable;
    }

    /** 完成、清理成功或失败的互斥回执。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Finish {
        /** 协议版本。 */
        @NotNull @Min(1) @Max(1)
        private Integer schemaVersion;
        /** 报告结果的尝试 ID。 */
        @NotBlank @Pattern(regexp = UUID)
        private String attemptId;
        /** 结果类型。 */
        @NotBlank @Pattern(regexp = "built|cleaned|failed")
        private String result;
        /** 构建成功清单。 */
        @Valid
        private Manifest manifest;
        /** 失败信息。 */
        @Valid
        private Failure error;
    }

    /** 授权检查只接收候选定位键。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Candidate {
        /** 知识记录 ID。 */
        @NotBlank @Pattern(regexp = NUMBER)
        private String knowledgeId;
        /** 源文件版本。 */
        @NotBlank @Pattern(regexp = NUMBER)
        private String sourceVersion;
        /** 候选所属构建 ID。 */
        @NotBlank @Pattern(regexp = UUID)
        private String buildId;
        /** 切片 ID。 */
        @NotBlank @Pattern(regexp = SHA256)
        private String chunkId;
    }

    /** 一次授权批次绑定已受理客服运行。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Candidates {
        /** 客服运行 ID。 */
        @NotBlank @Pattern(regexp = UUID)
        private String runId;
        /** 待授权候选。 */
        @NotNull @Size(max = 160)
        private List<@NotNull @Valid Candidate> candidates;
    }

    /** 待交给模型的代表切片与用户可见的短摘录。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Evidence {
        /** 代表切片定位。 */
        @NotNull @Valid
        private Candidate candidate;
        /** 本轮应用生成的引用 ID。 */
        @NotBlank @Pattern(regexp = UUID)
        private String citationId;
        /** 从一开始的 PDF 物理页码。 */
        @NotNull @Min(1) @Max(100)
        private Integer page;
        /** 用户可见的受限摘录。 */
        @NotBlank @Size(max = 500)
        private String excerpt;
    }

    /** 每轮至多为五段证据签发收据。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EvidenceBatch {
        /** 客服运行 ID。 */
        @NotBlank @Pattern(regexp = UUID)
        private String runId;
        /** 本轮模型输入使用的证据。 */
        @NotNull @Size(max = 5)
        private List<@NotNull @Valid Evidence> evidence;
    }
}
