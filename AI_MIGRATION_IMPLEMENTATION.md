# 星海智伴 AI 迁移实施设计

> 基线核对日期为 2026-11-30。本文描述当前源码与待实施方案。接口、字段和模块标为「目标」时，表示需要在迁移中实现。

## 1. 迁移目标

星海智伴在 `xhzb-agent` 中实现两个独立的 Agent。**客服 Agent** 面向管理端「智询」，负责多轮对话、知识库检索及护理目录查询。**健康评估 Agent** 面向现有评估表单，在独立入口执行两阶段分析，输出可校验的结构化结果。两个 Agent 共用 Python 运行基础和模型客户端，可独立配置模型、提示词、超时与并发预算。Java 继续承担统一业务入口、鉴权、数据访问和结果落库。

首期交付会话及 SSE、手动触发并可恢复的知识入库、带原文页码的 RAG、六个受控护理目录查询工具以及健康评估双阶段迁移。首期工具范围限定为护理项目、护理等级、护理计划，健康记录和评估报告通过原业务界面访问。

## 2. 当前代码基线

| 部分 | 当前源码与差距 |
| --- | --- |
| Java 工程 | `xhzb-service` 当前分支 `dev04-spring-ai`，HEAD `efc48a0`。`pom.xml` 使用 Java 17、Spring Boot 3.5.0、Spring AI BOM 1.1.8。Web 入口沿用 Spring MVC。 |
| 客服聊天 | `ChatController.chat(String prompt)` 处理 `/ai/chat`，返回 `text/html` 的 `Flux<String>`，只把当前 prompt 交给模型。`SecurityConfig` 把 `/ai/chat` 放在匿名许可列表。Java 端没有 `/ai/history` 路由或会话持久化。 |
| 管理端智询 | `xhzb-ui` 当前分支 `master`，HEAD `019a8dc`。`ai.js` 用 POST 拼接 `prompt` 和 `chatId` 查询参数，并已请求历史、详情、删除路由。`zhixun/index.vue` 拼接文本流、使用临时会话 ID，并通过 `v-html` 渲染 Markdown。 |
| 知识库 | `KnowledgeBaseController` 已有上传及 CRUD。`KnowledgeBaseServiceImpl.insertKnowledgeBase` 新增时从 OSS 下载，Python 调用留空，并把切片 ID 占位写入 `remark`。批量删除先调用 OSS 删除，单条 Service 删除走另一条路径。`knowledge_base` 表已有启用状态，缺少构建版本与执行状态。页面提示 10MB，实际上传校验为小于 2MiB。 |
| 文件存储 | `OSSAliyunFileStorageService.store` 会将配置 Bucket 设置为公开读，捕获部分 OSS 异常后仍拼接并返回 URL。知识库页面直接预览 `documentUrl`，健康评估组件通过通用上传获得 URL，详情页直接链接 `medicalReport`。 |
| 健康评估 | `HealthAssessmentController` 暴露 `POST /nursing/healthAssessment/assessmentData` 与 `GET /nursing/healthAssessment/report/{id}`，两者缺少方法级权限。`HealthAssessmentServiceImpl.assessmentData` 在同一个事务内保存表单、调用两次模型并写报告，且忽略保存表单返回的 ID，后续直接读取 `dto.getId()`。评估实体有取消状态，前端请求 `PUT /nursing/healthAssessment/{id}`，当前 Controller 没有对应路由。 |
| Python | `xhzb-agent` 已有 `src/xhzb_agent`、`pyproject.toml` 和 `.python-version`。仓库尚无提交，现有 CLI 打印问候语，依赖为空，当前本地基线为 Python 3.11。FastAPI、Agent、Worker 和模型适配均待实现。 |
| 业务工具 | 护理项目、等级、计划已有带 `@PreAuthorize` 的列表、详情接口。当前工作区可见护理任务 CRUD、每日生成和家属管理代码，首期 Agent 工具仍限定为护理目录。 |

源码入口见 [Java 护理模块](xhzb-nursing-platform/src/main/java/com/xhzb/nursing)、[安全配置](xhzb-framework/src/main/java/com/xhzb/framework/config/SecurityConfig.java)、[OSS 实现](xhzb-oss/src/main/java/com/xhzb/oss/client/OSSAliyunFileStorageService.java)、[数据库快照](sql/xhzb.sql)、[管理端护理 API](../xhzb-ui/src/api/nursing)、[管理端护理页面](../xhzb-ui/src/views/nursing)、[Python 项目配置](../xhzb-agent/pyproject.toml)。

## 3. 目标架构与两个 Agent

Java 的 Agent 接入代码统一放在 [`xhzb-agent` 模块](xhzb-agent/src/main/java/com/xhzb/agent)，由 `xhzb-admin` 装配。客服会话、SSE 代理、Python 客户端，以及后续评估 Agent 接入和 Worker 内部接口都归入该模块。SQL 增量脚本通过仓库的 `sql/` 目录管理。

| 组件 | 责任 |
| --- | --- |
| 管理端 Vue | 继续只请求 Java。智询处理会话与 SSE，知识库展示解析状态和来源，健康评估保留现有表单和报告页面。 |
| Java | 验证用户身份和操作权限、校验资源范围。负责业务 MySQL、聊天历史、评估事务、OSS 私有文件、知识任务与活动版本。提供模型调用客户端和 Worker 内部控制接口。 |
| Python API | FastAPI 承载两个独立 Agent，转换 SSE/JSON 契约，管理模型、检索和业务客户端。 |
| Python Worker | 以独立进程领取知识构建/向量清理任务，处理 PDF、切片、BGE-M3 和 Milvus，通过 Java 内部接口汇报进度和结果。 |
| Milvus | 保存按构建隔离的向量和片段定位字段。Java MySQL 中的活动版本及授权判断决定片段能否被使用。 |

| | 客服 Agent | 健康评估 Agent |
| --- | --- | --- |
| 场景模块 | `scenarios/customer_service` | `scenarios/health_assessment` |
| Python 内部入口 | `POST /v1/chat/runs`，返回 SSE | `POST /v1/assessments/health`，返回两阶段 JSON |
| 运行方式 | LangChain Agent 根据问题决定是否调用已注册的检索、护理查询工具，在预算内生成回复 | 固定流程先做能力分析，再做体检报告分析。两个步骤都成功且通过结构校验后返回结果 |
| 状态与数据 | Java 按用户和会话提供有限历史，Python 只保存本次运行上下文 | 每次只接收当前评估必要字段和体检文本，独立请求上下文 |
| 工具与结果 | RAG 和六个只读业务工具。输出文本、工具状态与引用 | 固定两次模型调用。Java 计算入住建议、对应护理等级，写入完整报告 |
| 独立配置 | 客服模型、客服提示词版本、最大工具次数、输出预算、流式超时 | 评估模型、能力与体检提示词版本、阶段及总超时、结构校验 |

Java 根据页面入口直接调用对应 Agent。客服 Agent 的工具注册表只包含咨询能力。知识构建由 Worker 处理，评估流程可在场景内用两个显式节点落地，后续有条件分支或恢复需求时再接入 LangGraph。首期生成模型继续使用现有 OpenAI 兼容上游作为联调基线，聊天与评估的配置独立加载。

目标 Python 目录沿用现有包名，按阶段补齐。

~~~text
src/xhzb_agent/
  bootstrap.py              # 组装 FastAPI、模型客户端和启用的能力
  core/                     # 配置、请求上下文、错误、日志
  transport/http/           # API DTO、SSE、健康检查
  models/                   # 生成模型驱动和结构化输出适配
  agent/                    # 客服运行接口、工具注册与执行预算
  biz/                      # 受控 Java HTTP 客户端
  rag/                      # PDF、切片、检索与 BGE-M3/Milvus 适配
  scenarios/
    customer_service/
    health_assessment/
  workers/                  # 构建、租约续期、向量清理
~~~

场景负责组合工具和模型，通用 Agent 模块依赖运行与工具接口。替换生成模型更新 `models`，替换向量库更新 `rag` 适配器，新增业务查询先在 Java 明确授权和响应，再注册到客服场景。Java 可通过配置独立切换聊天和评估的上游。Python API、Worker 使用各自所需的配置与凭据。

## 4. 跨服务约定

- 管理端继续使用 Java 用户令牌。Java 到 Python API、Python Worker 到 Java 内部路由使用独立机器凭据和受限网络。后台凭据只覆盖指定任务动作。在线护理工具优先复用当前用户令牌，请求级保存且只出站到固定 Java 地址，由 Java 每次重新认证和授权。
- 受信任的运行上下文由 Java 构造。模型只能填写工具的业务参数，目标地址、权限和调用者身份由应用提供。用户令牌、机器凭据、体检原文和完整工具结果禁止写入运行日志。令牌排除于提示词、数据库、任务和模型运行状态。
- 新 DTO 统一 camelCase，跨服务 ID 采用字符串。Java 普通业务响应继续使用 `AjaxResult` 或 `TableDataInfo`。Python JSON 成功响应为 `{ok,data,traceId}`，失败为 `{ok:false,error:{code,message,retryable},traceId}`。内部 HTTP 状态与鉴权、冲突、限流及上游失败对应。调用现有 Java 路由时同时检查 HTTP 状态及响应体的 `code`。
- `requestId` 表示调用方幂等键，`runId` 标识一次推理，`jobId` 标识持久任务，`traceId` 只串联日志。日志记录阶段、耗时、结果码和必要的资源 ID。请求带总截止时间，只读重试消耗同一预算。提交响应丢失时使用幂等键查回原结果。
- Python 提供 `/health/live` 和 `/health/ready`。就绪检查覆盖当前进程启用的组件，日志和健康响应只报告受控状态。依赖及版本完成真实驱动联调后写入锁文件。

## 5. 客服 Agent

### 5.1 聊天与历史

| 目标 Java 路由 | 契约 |
| --- | --- |
| `POST /ai/chat` | JSON `{requestId,chatId?,prompt}`，`text/event-stream`。省略 `chatId` 时由 Java 创建会话。上线时移出匿名许可列表并增加聊天权限。 |
| `GET /ai/history` | 按当前用户分页返回会话 ID、标题、更新时间和最新运行状态。 |
| `GET /ai/history/{chatId}` | 校验会话归属，返回消息、引用及执行状态。 |
| `DELETE /ai/history/{chatId}` | 校验归属后隐藏会话并作废活动运行。 |

Java 用 `ai_chat_session` 保存归属和活动 `runId`，`ai_chat_message` 保存消息及引用，`ai_chat_run` 保存请求键、输入摘要和状态。`(ownerUserId, requestId)` 唯一，同键同请求返回 `409 REQUEST_ALREADY_ACCEPTED` 及既有会话和运行 ID，前端读取历史恢复状态。同键异参返回 `409 IDEMPOTENCY_CONFLICT`。同一会话只允许运行一轮，通过会话行原子领取。Java 在开始回流前提交用户消息和运行记录，确认运行仍有效后再保存助手结果。通过租约和对账释放崩溃遗留的活动槽。查询历史可恢复结束状态和已持久化文本。

在线流程为 Vue → Java → 客服 Agent → Java → Vue。Java 按消息预算装配已完成的历史轮次。每条助手消息同时保存实际进入模型的知识构建及护理查询权限依赖，供下一轮和历史读取时复核。依赖失效时，下一轮跳过整条助手消息，历史页面显示受控占位。历史页面可以显示已被替换但仍授权访问的旧版本引用。会话数据、模型会话执行和超时恢复均以 Java 运行记录为准。

### 5.2 流式协议

Java 发出 `accepted`，包含服务端 `chatId`、`runId`、`requestId`。Python 流返回 `text_delta`、`tool_started`、`tool_finished`、`citation`，由 Java 转发并校验运行状态。每个业务事件包含 `schemaVersion`、`eventId`、`runId`、`type`、`data`。Python 通过内部 `done` 明确本轮结果。Java 消费该事件并提交最终状态后，发送自己的 `done`，状态为 `completed`、`failed` 或 `cancelled`。流开始后失败时发送受控 `error` 和 `done`。Python 提前 EOF 按中断处理。浏览器断网时以历史状态为准。

Java 保持 Spring MVC，流转发按事件读取、刷新并支持终止下游连接。设置心跳、代理禁缓冲、连接和总运行超时。前端替换 `ai.js` 的查询参数和 `zhixun` 的临时 ID，按 SSE 边界增量解码，支持 UTF-8 跨分块、CRLF、多帧、心跳和断开。页面退出停止读取在线请求。模型文本以纯文本或清洗后的 Markdown 渲染。

### 5.3 护理目录工具

| 工具 | Java 现有路由 | 查询参数及权限 |
| --- | --- | --- |
| `search_nursing_projects` | `GET /nursing/project/list` | `name`、分页，`nursing:project:list` |
| `get_nursing_project` | `GET /nursing/project/{id}` | 项目 ID，`nursing:project:query` |
| `list_nursing_levels` | `GET /nursing/nursingLevel/list` | `name`、分页，`nursing:nursingLevel:list` |
| `get_nursing_level` | `GET /nursing/nursingLevel/{id}` | 等级 ID，`nursing:nursingLevel:query` |
| `list_nursing_plans` | `GET /nursing/nursingPlan/list` | `planName`、分页，`nursing:nursingPlan:list` |
| `get_nursing_plan` | `GET /nursing/nursingPlan/{id}` | 计划 ID，`nursing:nursingPlan:query` |

Java 校验角色及实际数据范围，Python 校验工具名、输入类型、分页上限和时限，对模型只返回必要字段。拒绝、令牌过期和上游故障分别标明，禁止改用服务凭据执行目录查询。工具前端事件只含工具名、调用 ID、状态和错误码。审计按真实操作者、运行/工具调用 ID、资源 ID、结果和耗时记录，并覆盖授权拒绝。

## 6. 知识入库与 RAG

### 6.1 产品入口与文件迁移

保留 `/nursing/knowledgeBase` 路由族。上传和保存是第一步，用户在列表点击解析是第二步。表单沿用标题、分类、标签、优先级、启用状态。专用写入 DTO 只接收允许修改的字段。保存文件版本和知识记录后立即返回记录 ID，解析在提交任务后独立运行，页面重新打开可查回状态。

| 目标 Java 路由 | 行为 |
| --- | --- |
| `POST /nursing/knowledgeBase/upload` | 使用新增权限和配置化文件限制，校验 PDF 类型与大小，保存私有对象，返回 `uploadId` 与显示信息。 |
| `POST /nursing/knowledgeBase`、`PUT /nursing/knowledgeBase` | 绑定本用户上传记录或更新元数据。换文件生成 `sourceVersion`，原活动构建继续服务至新构建发布或停用。 |
| `POST /nursing/knowledgeBase/{id}/parse` | 首次、失败重试及重建的统一入口，接受 `requestId`，返回 `202`、`jobId` 和状态。 |
| `GET /nursing/knowledgeBase/{id}/parse-status` | 返回当前请求、阶段、失败码、活动构建与源版本，列表同步显示摘要。 |
| `GET /nursing/knowledgeBase/{id}/source?sourceVersion=…&page=…` | 校验访问权限和版本关系，提供受控 PDF 预览，页码为 PDF 从 1 开始的物理页。 |
| `DELETE /nursing/knowledgeBase/{ids}` | 立即隐藏并使在途构建失效，返回已受理结果。批量和单条共用生命周期逻辑。 |

新知识库文件与体检报告走 Java 私有存储入口，上传失败要显式返回，Java 内部按对象 key 打开文件。管理端由 Java 校验权限后读取预览。当前公开读 Bucket 还被通用上传使用，迁移新增独立的私有 Bucket 或等效的隔离存储策略，避免通用上传把私有 Bucket 重新设为公开读。旧文件先盘点引用及对象权限，校验归属、大小与摘要，复制到私有存储后切换引用，验证直接访问旧对象的匿名权限已撤销。旧公开对象有其他功能引用时同步迁移引用后再撤销，失败记录留待处理。健康评估页替换通用组件的上传目标和直链预览。首期处理可提取文本的 PDF，空文本、扫描件或加密文件返回明确状态。

### 6.2 执行状态与版本发布

Java MySQL 持有一份权威任务记录。提交解析时，在同一事务保存目标源版本、任务和文档当前任务指针。现有任务仍有效时重复提交返回原 `jobId`。同一个任务的自动重试复用 `jobId`，用户重新提交生成新任务。知识配置启停和元数据修改可独立进行，换文件或删除才作废旧任务指针。

Worker 通过 Java 的内部接口领取任务，避免跨服务提交双写。目标内部路由为 `POST /internal/ai/knowledge/jobs/claim`、`POST /internal/ai/knowledge/jobs/{jobId}/heartbeat`、`GET /internal/ai/knowledge/jobs/{jobId}/source`、`POST /internal/ai/knowledge/jobs/{jobId}/finish`、`GET /internal/ai/knowledge/jobs/{jobId}`。Java 原子领取可执行任务，为每次领取分配不可复用的 `attemptId` 与租约。进度、取文件、续租和结果提交均检查任务与尝试的绑定关系。内部取文件只读取任务已登记的版本。

1. Worker 解析 PDF、按页切片、批量生成 BGE-M3 稠密向量。片段记录 `knowledgeId`、`sourceVersion`、`buildId`、`chunkId`、物理页码和内容定位。每次尝试有独立 `buildId`，同一构建内的片段 ID 稳定，以幂等方式写入 Milvus。向量维度随模型与 collection 配置校验，BGE-M3 首期采用 1024 维。
2. Worker 验证该构建的向量及清单完整性，并确认查询侧可读，再提交结果。Java 在短事务检查当前 `attemptId`、有效租约、当前源版本、当前任务和删除状态，原子切换活动构建并标记成功。重复提交按已记录结果应答。结果未知时先查任务，待确认后再清理构建。
3. 进程崩溃、超时或可重试错误由 Java 根据租约和退避重新开放领取，超过重试预算时标记失败。旧 Worker 即使晚写向量，其构建也无法发布。构建失败保留旧活动构建。页面显示排队、处理中、成功、失败和必要的阶段信息，另行显示当前可用版本。
4. 删除先撤销可见性，再通过持久清理任务执行。每次尝试在领取时登记 `buildId`，方便清理被中断的构建。Java 只对已确认不活动的构建下发精确清理目标，Worker 按 `buildId` 清理向量。对账任务复扫已过期尝试的残留，覆盖晚到写入。Java 根据活动版本、历史引用和保留策略清理 OSS 原文。物理清理失败记录状态并可重试。

### 6.3 召回与引用

- 使用与入库一致的模型、归一化与 collection。Milvus 返回候选后，通过固定 Java 内部入口以当前用户身份批量核验文档启用、现行 `buildId`、版本和可见范围。只有通过检查的片段进入模型。授权不可用时报告知识源不可用。文档被禁用或删除后，后续执行的可见性检查立即拒绝。
- 首期按已授权的知识库访问权限和文档状态开放知识范围。上线前由业务负责人确认共享范围，需部门或机构隔离时把范围过滤实现在 Java 同一个授权入口，并用于检索、历史上下文和预览。
- 应用给真实命中分配 `citationId`，校验模型引用与命中集合的对应关系。`citation` 事件带知识 ID、标题、源版本、构建 ID、页码和受限摘录。前端打开 Java 预览时重新鉴权。历史回答所指版本保留且文档仍启用、用户仍有访问权时可查看，源文件撤销或超过保留期时明确标记原文不可用。
- 新 Embedding 模型或切片规则用新的 `pipelineVersion` 重建并验证，完成后切换。查无授权资料时明确呈现资料不足。文档片段和工具返回均作为外部数据处理。

## 7. 健康评估 Agent

保持 Java `POST /nursing/healthAssessment/assessmentData`、`GET /nursing/healthAssessment/report/{id}`，成功仍由 `AjaxResult.data` 返回评估 ID 或报告。补充提交和查阅的操作权限及资源范围检查。前端现有取消按钮迁至明确的 `POST /nursing/healthAssessment/{id}/cancel`。评估 Agent 独立运行，每次接收版本化输入和请求 ID，结果直接交给 Java，供评估页面展示。

1. **准备。** Java 校验表单、评估状态、访问范围及私有报告归属，短事务保存表单、`inputRevision` 和运行记录。使用 `insertOrUpdateHealthAssessment` 返回的 `assessmentId`，覆盖首次提交没有 ID 的情况。每条评估同一时间只允许一个有效运行。请求幂等键按操作者和提交内容去重，能够处理新建请求响应丢失。
2. **调用。** Java 在事务之外按登记文件读取 PDF，限制字节、页数和文本量，显式关闭流并处理解析失败。向 `POST /v1/assessments/health` 发送四项能力等级、近 30 天相关风险次数、疾病与画钟测试结果、当前体检文本。评估 ID 用于关联。姓名、身份证号、联系方式排除在模型请求和提示词外，体检文本先做标识符脱敏。
3. **分析。** Python 从 `SystemConstant.USER_PROMPT1/2` 迁移并版本化提示词。能力阶段返回 `preLevel`、`finalLevel`、`reason`。体检阶段返回 `healthScore`、`riskLevel`、`abnormalData`、`systemScore`、`summarize`。能力等级和风险枚举沿用当前提示词，异常项和八个系统分值字段沿用 `AbnormalDataVO`、`HealthReportResultVO.SystemScore`。验证必填、枚举、有限数值和 0–100 分值范围，原文缺少证据时按约定返回受控错误或明确缺失。
4. **落库。** Java 二次验证输出，在短事务确认 `runId`、`inputRevision` 和评估状态后一次性写入完整报告，更新评估主表。`health_assessment_report` 现有详情查询期望每个评估只有一份报告，迁移前先排查重复记录，再采用唯一约束或等效数据库约束保证。模型失败、取消或旧结果晚到时不会写成完成，运行单独记录失败或失效原因。
5. **重试与取消。** 前端仍等待同步结果，Java 客户端和 Python 使用一个总截止时间。提交超时可通过 `GET /nursing/healthAssessment/runs/{requestId}` 查询本操作者的原运行和评估 ID，失败后用新请求键重试。同一版本成功已有报告时返回既有结果。取消在 Java 作废活动运行，已完成结果保持既有业务状态。

Java 保持现有规则。健康分达到 60 建议入住，按 `≥90` 三级护理、`≥80` 二级护理、`≥70` 一级护理、`≥60` 特级护理、`<60` 不建议入住。评估进度仍为 `0` 评估中、`1` 已完成、`2` 已取消，失败原因通过运行状态返回。报告初始入住状态为未入住。评估输入、结果和私有原文只进入健康评估业务链路。

## 8. 增量数据变更

| Java MySQL 目标 | 关键约束 |
| --- | --- |
| `ai_chat_session`、`ai_chat_message`、`ai_chat_run` | 用户归属，运行和消息顺序索引，用户与请求键唯一，活动运行按会话原子更新。 |
| OSS 私有文件登记及 `knowledge_file_version` | 上传者、用途、对象 key、摘要、大小、有效期、绑定状态。知识 ID 与源版本唯一。健康报告引用独立绑定评估及访问范围。 |
| `knowledge_base` 扩展 | 当前源版本、活动构建、当前任务、解析状态、逻辑删除时间。`status` 继续为启用/禁用，`remark` 继续为备注。 |
| `knowledge_job`、`knowledge_job_attempt` | 构建/清理类型、请求键、阶段、下次执行时间、租约、当前尝试、结果清单。轮询索引覆盖状态与可领取时间，保留每次构建的向量定位以供对账。 |
| `health_assessment` 扩展及 `ai_assessment_run` | 输入版本、活动运行、操作者、请求键、状态、错误和提示词/结果版本。已有主表、采集表、报告表继续承担业务数据。 |

以实际数据库结构校验增量 DDL。依次添加兼容字段、回填、校验、上线读写路径。`sql/xhzb.sql` 只用于核对结构，含清表语句。旧知识 `remark` 中空值或占位 JSON 保留原值，迁移后没有经校验的活动构建时从未解析状态进入。旧报告继续可读，评估 ID 关系和重复记录在添加约束前盘点。知识库 `category`、`priority` 的 SQL 数字类型与 Java 表单/实体映射在回归中单独核对。

## 9. 实施顺序、切换与验收

| 阶段 | 要交付的改动 | 验收标准 |
| --- | --- | --- |
| 1. 契约和双 Agent 骨架 | 延续 `xhzb_agent` 包，在 FastAPI 中建立客服、健康评估入口和独立配置；建立启用组件的就绪检测、版本化 DTO 与契约用例。 | 两个入口可独立调试，错误配置显式失败，机器凭据越权请求被拒绝。 |
| 2. 客服对话 | Java 模型客户端、聊天权限、会话和流代理，Vue 智询历史、发送、事件解析。 | 多轮历史、跨用户隔离、重发幂等、同会话并发、运行中删除、断网、跨块及流错误均按契约处理。 |
| 3. 健康评估 Agent | 拆分 Java 事务，建立私有报告上传/预览、两阶段调用、运行状态与取消，保留原成功返回和报告页。 | 首次无 ID 提交、既有表单和报告、各分档边界、模型超时和失败、取消、旧结果晚到、并发重试、跨范围报告拒绝均覆盖。 |
| 4. 知识入库与引用 | 知识文件私有化、数据迁移、Java 持久任务、Worker、本地 BGE-M3、Milvus 及来源预览。 | 保存只入元数据，解析后离页可恢复。杀 Worker 后用新尝试续作。失败保留发布版本，双击、晚到结果、解析中删除和清理失败可恢复。已知问题可追到准确 PDF 页及版本，停用后片段不再进入新请求。 |
| 5. 配置护理工具 | 注册六个现有 Java 查询工具并串联权限、响应裁剪、审计。 | 项目、等级、计划均实际查询成功。无权限、令牌过期、伪造工具参数与 Java 故障分别可观测。 |
| 6. 切换与清理 | 部署增量数据库、私有文件和 Agent，联调真实模型、嵌入和向量库。客服与健康评估分开切换。验收后移除 `SpringAIConfig`、`spring.ai` 配置、父 POM 中的 Spring AI BOM、护理模块的 OpenAI Starter 及模板残留导入。 | Java 和 Vue 构建通过，Python 契约和端到端验收通过。检查 Maven 依赖树、Spring AI import 及配置。健康评估仍使用的 PDFBox 及其他业务依赖正常。 |

引入新路由、页面和数据库字段后再启用对应能力。客服的新 JSON/SSE 契约随 Vue 智询页面成对切换，回滚保留聊天数据库和新增权限。健康评估通过 Java 客户端切换上游，在兼容窗口让旧模型路径使用同一业务校验和落库规则。每次运行绑定启动时选择的上游，失败时按运行状态提示或重试。回滚时先停止发放新 Worker 任务，让在途任务完成或租约失效，再切流。回滚保留活动构建和新增结构，文件始终从私有入口读取。

部署需填写生成模型及密钥引用、Java/Python 地址和受限凭据、私有 OSS Bucket、MySQL/Milvus 地址、BGE-M3 权重和设备、请求/并发预算及文件保留策略。上线前完成真实环境的三条演示链路。客服带引用定位到 PDF 页。知识解析在 Worker 重启后继续。健康评估生成兼容的报告，并能展示失败后的重试结果。工具权限使用两个权限不同的测试账号，评估使用合成或脱敏报告。
