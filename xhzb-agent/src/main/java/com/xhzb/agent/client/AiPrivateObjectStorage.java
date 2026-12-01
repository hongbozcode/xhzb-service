package com.xhzb.agent.client;

import com.aliyun.oss.ClientException;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.model.CannedAccessControlList;
import com.aliyun.oss.model.ObjectMetadata;
import com.aliyun.oss.model.PutObjectRequest;
import com.xhzb.common.exception.ServiceException;
import com.xhzb.oss.properties.AliOssConfigProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

/** 对象键由登记服务生成。通用上传仍可能修改它使用的 Bucket ACL。 */
@Component
public class AiPrivateObjectStorage {
    private final OSS client;
    private final AliOssConfigProperties publicStorage;
    private final String bucket;

    public AiPrivateObjectStorage(OSS client, AliOssConfigProperties publicStorage,
            @Value("${xhzb.ai.files.bucket:${XHZB_AI_PRIVATE_BUCKET:}}") String bucket) {
        this.client = client;
        this.publicStorage = publicStorage;
        this.bucket = bucket.trim();
    }

    public void putPdf(String key, byte[] bytes) {
        verifyPrivateBucket();
        ObjectMetadata metadata = new ObjectMetadata();
        metadata.setContentType("application/pdf");
        metadata.setContentLength(bytes.length);
        // ACL 随上传请求提交，避免先上传再改对象 ACL 的窗口。
        metadata.setObjectAcl(CannedAccessControlList.Private);
        try {
            client.putObject(new PutObjectRequest(bucket, key, new ByteArrayInputStream(bytes), metadata));
        } catch (OSSException | ClientException ex) {
            throw new ServiceException("私有文件上传失败", 503);
        }
    }

    public byte[] read(String key, int expectedSize) {
        verifyPrivateBucket();
        try (InputStream input = client.getObject(bucket, key).getObjectContent()) {
            byte[] bytes = input.readNBytes(expectedSize + 1);
            if (bytes.length != expectedSize) {
                throw new ServiceException("私有文件大小与登记不一致", 502);
            }
            return bytes;
        } catch (IOException | OSSException | ClientException ex) {
            throw new ServiceException("私有文件读取失败", 503);
        }
    }

    /** 仅用于清理未完成登记的随机对象。 */
    public void discard(String key) {
        client.deleteObject(bucket, key);
    }

    private void verifyPrivateBucket() {
        if (bucket.isBlank() || bucket.equalsIgnoreCase(publicStorage.getBucketName())) {
            throw new ServiceException("AI 私有文件存储尚未配置", 503);
        }
        try {
            if (client.getBucketAcl(bucket).getCannedACL() != CannedAccessControlList.Private) {
                throw new ServiceException("AI 私有文件存储配置无效", 503);
            }
        } catch (OSSException | ClientException ex) {
            throw new ServiceException("无法确认 AI 存储的私有权限", 503);
        }
    }
}
