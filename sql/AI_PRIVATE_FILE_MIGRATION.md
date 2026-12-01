# AI 旧文件迁移

1. 在目标库备份评估主表、采集表和知识表。执行 `20261130_ai_private_file.sql` 和 `20261130_ai_health_assessment.sql`。运行后者前核对查询列出的重复报告及相关入住记录，由业务负责人确认保留记录。唯一索引创建失败时先处理重复数据。
2. 配置 `XHZB_AI_PRIVATE_BUCKET`，使用与通用上传分开的私有 Bucket。应用实例需要查询该 Bucket 的 ACL，并在受限前缀下读写对象。开启 Bucket 阻止公共访问，核对 Bucket 策略和 CDN。应用只接收 UUID 文件引用。
3. 在受限会话中盘点旧引用。体检文件来自 `health_assessment_data_collection.health_assessment` 的 `$.recent30Days.medicalReport`。知识文件来自 `knowledge_base.document_url`。按已审核的旧 Bucket 和对象键匹配引用，核对记录、所属操作者和关联到同一对象的其他业务。拒绝任意域名、未知归属、不可读及超限文件。盘点输出含旧链接时按私有健康数据管理。
4. 计算旧对象 SHA-256 和字节数，复制到私有 Bucket 的随机键 `ai/HEALTH_REPORT/<uuid>.pdf` 或 `ai/KNOWLEDGE_SOURCE/<uuid>.pdf`，使用私有对象 ACL。重新从私有 Bucket 下载校验摘要、字节数、PDF 格式和页数，再从无凭据的独立客户端请求新对象，确认无法匿名读取。记录校验结果及失败原因。重跑时查 `ai_private_file` 的用途、业务 ID 和 `legacy_key_hash`，并复核已登记对象，避免重复复制或切换。该摘要使用规范化旧 Bucket 名、换行和精确对象键的 UTF-8 文本计算。
5. 按业务记录逐条切换。体检评估先冻结旧文件修改，在短事务锁定评估记录，检查无活动评估以及采集表仍指向盘点时的 URL。插入或复核对应私有登记，`bound_id` 为评估 ID，`owner_user_id` 为经核对的操作者 ID。更新 `health_assessment.private_report_file_id` 并增加 `input_revision`，同时用 `JSON_SET` 更新 `$.recent30Days.medicalReport` 为 UUID。更新原引用时使用旧 URL 作条件，行数不符则回滚。重跑遇到同一 UUID 时校验主表、采集表、登记三处一致，跳过已完成切换。知识文件先复制、校验和登记，引用切换需等 A12 的知识版本和授权预览上线后执行。
6. 在授权账号下验证私有预览，在无关账号下验证拒绝。确认旧对象的所有引用都完成切换后，撤销旧对象的匿名权限并清理 CDN 缓存，再实测旧 URL 匿名访问被拒。存在共享引用或失败记录时暂停该对象的撤权，保留待处理记录。回滚使用核验过的私有对象及登记，不重新开放匿名访问。

Java 使用 `XHZB_AI_ASSESSMENT_BASE_URL`、`XHZB_API_ASSESSMENT_TOKEN` 和可选的 `XHZB_AI_ASSESSMENT_TIMEOUT_SECONDS`。机器 Token 与 Python 环境使用相同值。部署前用合成 PDF 演练完整迁移并重复执行一次，核对第二次未改动引用、对象数量和摘要。
