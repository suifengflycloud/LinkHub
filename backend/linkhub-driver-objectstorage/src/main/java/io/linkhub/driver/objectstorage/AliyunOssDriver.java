package io.linkhub.driver.objectstorage;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.model.Bucket;
import com.aliyun.oss.model.ListObjectsV2Request;
import com.aliyun.oss.model.ListObjectsV2Result;
import com.aliyun.oss.model.OSSObject;
import com.aliyun.oss.model.OSSObjectSummary;
import com.aliyun.oss.model.ObjectMetadata;
import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.ConnectionTestResult;
import io.linkhub.common.model.ObjectBucketInfo;
import io.linkhub.common.model.ObjectEntry;
import io.linkhub.common.model.ObjectListResult;
import io.linkhub.common.model.PresignedUrlResult;
import io.linkhub.spi.ObjectStorageDriver;
import io.linkhub.spi.ResolvedEndpoint;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Aliyun OSS driver supporting Bucket listing/creation, hierarchical prefix browsing,
 * inline text preview/edit, upload, delete, and time-limited pre-signed download URLs.
 * Connection field mapping:
 * - host: OSS Endpoint (e.g. oss-cn-hangzhou.aliyuncs.com or https://oss-cn-shanghai.aliyuncs.com)
 * - username: AccessKey ID
 * - password: AccessKey Secret (stored encrypted in AES-256-GCM vault)
 * - apiToken (optional): STS Security Token
 * - databaseName (optional): Default Bucket Name
 */
@Component
public class AliyunOssDriver implements ObjectStorageDriver {

    @Override
    public Set<DataSourceType> supportedTypes() {
        return Set.of(DataSourceType.ALIYUN_OSS);
    }

    @Override
    public ConnectionTestResult testConnection(ResolvedEndpoint endpoint) {
        long start = System.currentTimeMillis();
        OSS client = createClient(endpoint);
        try {
            String defaultBucket = endpoint.profile().databaseName();
            if (defaultBucket != null && !defaultBucket.isBlank()) {
                boolean exists = client.doesBucketExist(defaultBucket.trim());
                long latency = System.currentTimeMillis() - start;
                return new ConnectionTestResult(
                        exists,
                        latency,
                        "Aliyun OSS (" + normalizeEndpoint(endpoint) + ")",
                        null,
                        exists ? "Verified bucket '" + defaultBucket + "' in " + latency + "ms"
                                : "Bucket '" + defaultBucket + "' does not exist or access denied",
                        Map.of("bucket", defaultBucket)
                );
            }
            List<Bucket> buckets = client.listBuckets();
            long latency = System.currentTimeMillis() - start;
            return new ConnectionTestResult(
                    true,
                    latency,
                    "Aliyun OSS (" + normalizeEndpoint(endpoint) + ")",
                    null,
                    "Authenticated to Aliyun OSS (" + buckets.size() + " buckets) in " + latency + "ms",
                    Map.of("buckets", String.valueOf(buckets.size()))
            );
        } catch (Exception e) {
            return new ConnectionTestResult(false, System.currentTimeMillis() - start, null, null, e.getMessage(), Map.of());
        } finally {
            client.shutdown();
        }
    }

    @Override
    public List<ObjectBucketInfo> listBuckets(ResolvedEndpoint endpoint) {
        OSS client = createClient(endpoint);
        try {
            String defaultBucket = endpoint.profile().databaseName();
            try {
                return client.listBuckets().stream()
                        .map(b -> new ObjectBucketInfo(
                                b.getName(),
                                b.getRegion(),
                                b.getLocation(),
                                b.getCreationDate() != null ? b.getCreationDate().toInstant() : null
                        ))
                        .toList();
            } catch (Exception e) {
                // Scoped RAM keys often only have permission for a single configured bucket
                if (defaultBucket != null && !defaultBucket.isBlank()) {
                    return List.of(new ObjectBucketInfo(defaultBucket.trim(), null, normalizeEndpoint(endpoint), null));
                }
                throw e;
            }
        } catch (Exception e) {
            throw new LinkHubException("OSS_LIST_BUCKETS_ERROR", "Failed to list Aliyun OSS buckets: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public void createBucket(ResolvedEndpoint endpoint, String bucketName) {
        OSS client = createClient(endpoint);
        try {
            client.createBucket(bucketName.trim());
        } catch (Exception e) {
            throw new LinkHubException("OSS_CREATE_BUCKET_ERROR", "Failed to create OSS bucket: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public ObjectListResult listObjects(ResolvedEndpoint endpoint, String bucket, String prefix, String continuationToken, int maxKeys) {
        OSS client = createClient(endpoint);
        try {
            String cleanPrefix = (prefix == null) ? "" : prefix;
            ListObjectsV2Request req = new ListObjectsV2Request(bucket)
                    .withPrefix(cleanPrefix)
                    .withDelimiter("/")
                    .withMaxKeys(Math.max(1, Math.min(maxKeys, 1000)));
            if (continuationToken != null && !continuationToken.isBlank()) {
                req.setContinuationToken(continuationToken);
            }
            ListObjectsV2Result res = client.listObjectsV2(req);
            List<ObjectEntry> entries = new ArrayList<>();

            if (res.getCommonPrefixes() != null) {
                for (String cp : res.getCommonPrefixes()) {
                    entries.add(new ObjectEntry(cp, displayName(cp, cleanPrefix), true, 0, null, "FOLDER", null));
                }
            }
            if (res.getObjectSummaries() != null) {
                for (OSSObjectSummary s : res.getObjectSummaries()) {
                    if (s.getKey().equals(cleanPrefix)) continue;
                    entries.add(new ObjectEntry(
                            s.getKey(),
                            displayName(s.getKey(), cleanPrefix),
                            s.getKey().endsWith("/"),
                            s.getSize(),
                            s.getETag(),
                            s.getStorageClass(),
                            s.getLastModified() != null ? s.getLastModified().toInstant() : null
                    ));
                }
            }
            return new ObjectListResult(bucket, cleanPrefix, entries, res.isTruncated(), res.getNextContinuationToken());
        } catch (Exception e) {
            throw new LinkHubException("OSS_LIST_OBJECTS_ERROR", "Failed to list OSS objects: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public byte[] getObjectBytes(ResolvedEndpoint endpoint, String bucket, String key, long maxBytes) {
        long limit = Math.max(1024, Math.min(maxBytes, 10 * 1024 * 1024));
        OSS client = createClient(endpoint);
        try (OSSObject obj = client.getObject(bucket, key);
             InputStream in = obj.getObjectContent();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                if (total + n > limit) {
                    throw new LinkHubException("OBJECT_TOO_LARGE", "Object exceeds preview limit (" + (limit / 1024) + " KB). Use Presigned URL to download.");
                }
                out.write(buf, 0, n);
                total += n;
            }
            return out.toByteArray();
        } catch (LinkHubException e) {
            throw e;
        } catch (Exception e) {
            throw new LinkHubException("OSS_GET_ERROR", "Failed to read OSS object: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public void putObjectBytes(ResolvedEndpoint endpoint, String bucket, String key, byte[] content, String contentType) {
        OSS client = createClient(endpoint);
        try {
            ObjectMetadata meta = new ObjectMetadata();
            meta.setContentLength(content.length);
            if (contentType != null && !contentType.isBlank()) {
                meta.setContentType(contentType);
            }
            client.putObject(bucket, key, new ByteArrayInputStream(content), meta);
        } catch (Exception e) {
            throw new LinkHubException("OSS_PUT_ERROR", "Failed to upload OSS object: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public void deleteObject(ResolvedEndpoint endpoint, String bucket, String key) {
        OSS client = createClient(endpoint);
        try {
            client.deleteObject(bucket, key);
        } catch (Exception e) {
            throw new LinkHubException("OSS_DELETE_ERROR", "Failed to delete OSS object: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public PresignedUrlResult generatePresignedUrl(ResolvedEndpoint endpoint, String bucket, String key, int expiresInSeconds) {
        int safeExp = Math.max(60, Math.min(expiresInSeconds, 86400));
        OSS client = createClient(endpoint);
        try {
            Date expiration = Date.from(Instant.now().plusSeconds(safeExp));
            URL url = client.generatePresignedUrl(bucket, key, expiration);
            return new PresignedUrlResult(bucket, key, url.toString(), safeExp);
        } catch (Exception e) {
            throw new LinkHubException("OSS_PRESIGN_ERROR", "Failed to generate OSS presigned URL: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public void closeConnection(String connectionId) {}

    private OSS createClient(ResolvedEndpoint endpoint) {
        String ep = normalizeEndpoint(endpoint);
        String accessKeyId = endpoint.profile().username();
        String accessKeySecret = endpoint.secrets().password();
        String stsToken = endpoint.secrets().apiToken();
        if (accessKeyId == null || accessKeyId.isBlank() || accessKeySecret == null || accessKeySecret.isBlank()) {
            throw new LinkHubException("OSS_MISSING_CREDENTIALS", "Aliyun OSS requires AccessKey ID and AccessKey Secret");
        }
        com.aliyun.oss.ClientBuilderConfiguration conf = new com.aliyun.oss.ClientBuilderConfiguration();
        conf.setConnectionTimeout(8_000);
        conf.setSocketTimeout(20_000);
        conf.setMaxErrorRetry(1);
        if (stsToken != null && !stsToken.isBlank()) {
            return new OSSClientBuilder().build(ep, accessKeyId, accessKeySecret, stsToken, conf);
        }
        return new OSSClientBuilder().build(ep, accessKeyId, accessKeySecret, conf);
    }

    private String normalizeEndpoint(ResolvedEndpoint endpoint) {
        String raw = endpoint.effectiveHost().trim();
        if (raw.startsWith("http://") || raw.startsWith("https://")) {
            return raw;
        }
        String scheme = endpoint.profile().sslEnabled() ? "https://" : "http://";
        return scheme + raw;
    }

    private String displayName(String fullKey, String prefix) {
        String rel = fullKey.startsWith(prefix) ? fullKey.substring(prefix.length()) : fullKey;
        return rel.endsWith("/") ? rel.substring(0, rel.length() - 1) : rel;
    }
}
