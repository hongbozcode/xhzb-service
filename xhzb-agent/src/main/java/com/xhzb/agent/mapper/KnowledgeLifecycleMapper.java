package com.xhzb.agent.mapper;

import com.xhzb.agent.domain.KnowledgeAttempt;
import com.xhzb.agent.domain.KnowledgeFileVersion;
import com.xhzb.agent.domain.KnowledgeJob;
import com.xhzb.nursing.domain.KnowledgeBase;
import org.apache.ibatis.annotations.*;

import java.util.List;

/** 锁定顺序始终为知识行、任务行、尝试行。 */
@Mapper
public interface KnowledgeLifecycleMapper {
    @Select("SELECT * FROM knowledge_base WHERE id = #{id} FOR UPDATE")
    KnowledgeBase lockDocument(long id);

    @Select("SELECT * FROM knowledge_base WHERE id = #{id} AND deleted_at IS NULL")
    KnowledgeBase document(long id);

    @Insert("INSERT INTO knowledge_base(title, category, tags, status, priority, remark, create_by, update_by) "
            + "VALUES(#{title}, #{category}, #{tags}, #{status}, #{priority}, #{remark}, #{createBy}, #{updateBy})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertDocument(KnowledgeBase document);

    @Update("""
            UPDATE knowledge_base SET title = #{title}, category = #{category}, tags = #{tags}, status = #{status},
              priority = #{priority}, remark = #{remark}, update_by = #{updateBy}, source_version = #{sourceVersion},
              current_job_id = #{currentJobId}, document_url = IF(#{newFile}, NULL, document_url)
            WHERE id = #{id}
            """)
    int saveDocument(KnowledgeBase document);

    @Update("UPDATE knowledge_base SET current_job_id = #{jobId} WHERE id = #{id}")
    int pointToJob(@Param("id") long id, @Param("jobId") String jobId);

    @Update("""
            UPDATE knowledge_base SET active_build_id = #{buildId}, active_source_version = #{sourceVersion}
            WHERE id = #{id} AND deleted_at IS NULL AND current_job_id = #{jobId} AND source_version = #{sourceVersion}
            """)
    int publish(@Param("id") long id, @Param("jobId") String jobId, @Param("sourceVersion") long sourceVersion,
                @Param("buildId") String buildId);

    @Update("""
            UPDATE knowledge_base SET deleted_at = #{now}, current_job_id = NULL, active_build_id = NULL,
              active_source_version = NULL, document_url = NULL WHERE id = #{id}
            """)
    int hide(@Param("id") long id, @Param("now") long now);

    @Select("SELECT * FROM knowledge_file_version WHERE knowledge_id = #{id} AND source_version = #{version}")
    KnowledgeFileVersion version(@Param("id") long id, @Param("version") long version);

    @Select("SELECT * FROM knowledge_file_version WHERE file_id = #{fileId}")
    KnowledgeFileVersion versionByFile(String fileId);

    @Insert("INSERT INTO knowledge_file_version(knowledge_id, source_version, file_id) VALUES(#{knowledgeId}, #{sourceVersion}, #{fileId})")
    int insertVersion(KnowledgeFileVersion version);

    @Update("""
            UPDATE knowledge_file_version SET retire_at = #{at}
            WHERE knowledge_id = #{id} AND source_version = #{version} AND retire_at IS NULL
            """)
    int retireVersion(@Param("id") long id, @Param("version") Long version, @Param("at") long at);

    @Update("""
            UPDATE knowledge_file_version SET retire_at = LEAST(COALESCE(retire_at, #{at}), #{at}), legacy_url = NULL
            WHERE knowledge_id = #{id}
            """)
    int retireDocument(@Param("id") long id, @Param("at") long at);

    @Select("""
            SELECT * FROM knowledge_file_version WHERE retire_at <= #{now} AND file_id IS NOT NULL
            AND purged_at IS NULL ORDER BY retire_at LIMIT 16
            """)
    List<KnowledgeFileVersion> retiredFiles(long now);

    @Update("""
            UPDATE knowledge_file_version SET purged_at = #{now} WHERE file_id = #{fileId} AND retire_at <= #{now}
            """)
    int markPurged(@Param("fileId") String fileId, @Param("now") long now);

    @Select("SELECT * FROM knowledge_job WHERE job_id = #{id}")
    KnowledgeJob job(String id);

    @Select("SELECT * FROM knowledge_job WHERE job_id = #{id} FOR UPDATE")
    KnowledgeJob lockJob(String id);

    @Select("SELECT job_id FROM knowledge_parse_request WHERE knowledge_id = #{id} AND request_id = #{key} FOR UPDATE")
    String requestJob(@Param("id") long id, @Param("key") String key);

    @Insert("INSERT INTO knowledge_parse_request(knowledge_id, request_id, job_id) VALUES(#{id}, #{key}, #{jobId})")
    int registerRequest(@Param("id") long id, @Param("key") String key, @Param("jobId") String jobId);

    @Insert("""
            INSERT INTO knowledge_job(job_id, knowledge_id, job_type, source_version, request_id, pipeline_version,
                  target_build_id, status, available_at)
            VALUES(#{jobId}, #{knowledgeId}, #{jobType}, #{sourceVersion}, #{requestId}, #{pipelineVersion},
                   #{targetBuildId}, #{status}, #{availableAt})
            """)
    int insertJob(KnowledgeJob job);

    @Update("""
            UPDATE knowledge_job SET status = #{status}, stage = #{stage}, error_code = #{errorCode},
              available_at = #{availableAt}, lease_until = #{leaseUntil}, attempt_id = #{attemptId},
              attempt_count = #{attemptCount} WHERE job_id = #{jobId}
            """)
    int updateJob(KnowledgeJob job);

    @Select("""
            SELECT * FROM knowledge_job WHERE pipeline_version = #{pipeline}
              AND ((status = 'queued' AND available_at <= #{now}) OR (status = 'running' AND lease_until <= #{now}))
            ORDER BY CASE WHEN status = 'running' THEN lease_until ELSE available_at END, job_id LIMIT 32
            """)
    List<KnowledgeJob> claimable(@Param("now") long now, @Param("pipeline") String pipeline);

    @Select("SELECT * FROM knowledge_job_attempt WHERE attempt_id = #{id} FOR UPDATE")
    KnowledgeAttempt attempt(String id);

    @Insert("""
            INSERT INTO knowledge_job_attempt(attempt_id, job_id, build_id, worker_id, status, hard_deadline)
            VALUES(#{attemptId}, #{jobId}, #{buildId}, #{workerId}, #{status}, #{hardDeadline})
            """)
    int insertAttempt(KnowledgeAttempt attempt);

    @Update("""
            UPDATE knowledge_job_attempt SET status = #{attempt.status}, manifest_sha256 = #{attempt.manifestSha256},
              chunk_count = #{attempt.chunkCount}, reconcile_at = #{reconcileAt} WHERE attempt_id = #{attempt.attemptId}
            """)
    int closeAttempt(@Param("attempt") KnowledgeAttempt attempt, @Param("reconcileAt") Long reconcileAt);

    @Select("""
            SELECT j.* FROM knowledge_job j JOIN knowledge_job_attempt a ON j.job_id = a.job_id
            WHERE a.build_id = #{buildId} AND j.job_type = 'build'
            """)
    KnowledgeJob buildJob(String buildId);

    @Insert("""
            INSERT INTO knowledge_job(job_id, knowledge_id, job_type, pipeline_version, target_build_id, status, available_at)
            VALUES(#{id}, #{knowledgeId}, 'cleanup', #{pipeline}, #{buildId}, 'queued', #{at})
            ON DUPLICATE KEY UPDATE
              attempt_count = IF(status IN ('completed', 'failed', 'cancelled'), 0, attempt_count),
              stage = IF(status IN ('completed', 'failed', 'cancelled'), NULL, stage),
              error_code = IF(status IN ('completed', 'failed', 'cancelled'), NULL, error_code),
              available_at = IF(status IN ('completed', 'failed', 'cancelled'), #{at}, available_at),
              status = IF(status IN ('completed', 'failed', 'cancelled'), 'queued', status)
            """)
    int queueCleanup(@Param("id") String id, @Param("knowledgeId") long knowledgeId,
                     @Param("pipeline") String pipeline, @Param("buildId") String buildId, @Param("at") long at);

    @Select("SELECT * FROM knowledge_job WHERE target_build_id = #{buildId} FOR UPDATE")
    KnowledgeJob lockCleanup(String buildId);

    @Select("""
            SELECT a.* FROM knowledge_job_attempt a JOIN knowledge_job j ON j.job_id = a.job_id
            WHERE a.reconcile_at <= #{now} AND j.job_type = 'build' AND j.pipeline_version = #{pipeline}
            ORDER BY a.reconcile_at LIMIT 32
            """)
    List<KnowledgeAttempt> dueReconciliation(@Param("now") long now, @Param("pipeline") String pipeline);

    @Update("UPDATE knowledge_job_attempt SET reconcile_at = NULL WHERE attempt_id = #{id} AND reconcile_at <= #{now}")
    int takeReconciliation(@Param("id") String id, @Param("now") long now);

    @Select("""
            <script>
            SELECT k.id, k.title, k.status, k.active_build_id, k.active_source_version FROM knowledge_base k
            JOIN knowledge_file_version v ON v.knowledge_id = k.id AND v.source_version = k.active_source_version
            JOIN ai_private_file f ON f.id = v.file_id AND f.bound_id = k.id AND f.purpose = 'KNOWLEDGE_SOURCE'
            WHERE k.deleted_at IS NULL AND k.status = 1 AND v.purged_at IS NULL AND k.id IN
            <foreach item="id" collection="ids" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<KnowledgeBase> visibleDocuments(@Param("ids") List<Long> ids);

    @Select("""
            SELECT COUNT(*) FROM JSON_TABLE(#{dependencies}, '$[*]' COLUMNS (
                knowledge_id BIGINT PATH '$.knowledgeId',
                source_version BIGINT PATH '$.sourceVersion',
                build_id VARCHAR(36) PATH '$.buildId'
            )) dep WHERE EXISTS (
                SELECT 1 FROM knowledge_job_attempt a
                JOIN knowledge_job j ON j.job_id = a.job_id
                JOIN knowledge_base k ON k.id = j.knowledge_id
                JOIN knowledge_file_version v ON v.knowledge_id = k.id AND v.source_version = j.source_version
                JOIN ai_private_file f ON f.id = v.file_id AND f.bound_id = k.id AND f.purpose = 'KNOWLEDGE_SOURCE'
                WHERE a.build_id = CONVERT(dep.build_id USING ascii) COLLATE ascii_bin
                  AND a.status = 'completed' AND a.chunk_count > 0
                  AND j.job_type = 'build' AND j.knowledge_id = dep.knowledge_id AND j.source_version = dep.source_version
                  AND k.deleted_at IS NULL AND k.status = 1 AND v.purged_at IS NULL
                  AND (v.retire_at IS NULL OR v.retire_at > #{now})
            )
            """)
    int countAccessibleBuilds(@Param("dependencies") String dependencies, @Param("now") long now);
}
