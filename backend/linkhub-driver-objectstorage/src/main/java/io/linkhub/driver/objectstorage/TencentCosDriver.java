package io.linkhub.driver.objectstorage;

import com.qcloud.cos.COSClient;
import com.qcloud.cos.ClientConfig;
import com.qcloud.cos.auth.BasicCOSCredentials;
import com.qcloud.cos.auth.BasicSessionCredentials;
import com.qcloud.cos.auth.COSCredentials;
import com.qcloud.cos.http.HttpProtocol;
import com.qcloud.cos.model.Bucket;
import com.qcloud.cos.model.COSObject;
import com.qcloud.cos.model.COSObjectSummary;
import com.qcloud.cos.model.ListObjectsRequest;
import com.qcloud.cos.model.ObjectListing;
import com.qcloud.cos.model.ObjectMetadata;
import com.qcloud.cos.region.Region;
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
 * Tencent Cloud COS driver supporting Bucket management, prefix browsing,
 * inline preview/edit, upload, delete, and time-limited pre-signed URLs.
 * Connection field mapping:
 * - host: COS Region (e.g. ap-guangzhou, ap-shanghai, ap-beijing)
 * - username: SecretId
 * - password: SecretKey (stored encrypted in AES-256-GCM vault)
 * - apiToken (optional): STS Session Token
 * - databaseName (optional): Default Bucket Name (format: bucketname-appid)
 */
@Component
public class TencentCosDriver implements ObjectStorageDriver {

    @Override
    public Set<DataSourceType> supportedTypes() {
        return Set.of(DataSourceType.TENCENT_COS);
    }

    @Override
    public ConnectionTestResult testConnection(ResolvedEndpoint endpoint) {
        long start = System.currentTimeMillis();
        COSClient client = createClient(endpoint);
        try {
            String defaultBucket = endpoint.profile().databaseName();
            if (defaultBucket != null && !defaultBucket.isBlank()) {
                boolean exists = client.doesBucketExist(defaultBucket.trim());
                long latency = System.currentTimeMillis() - start;
                return new ConnectionTestResult(
                        exists,
                        latency,
                        "Tencent COS (" + resolveRegion(endpoint) + ")",
                        null,
                        exists ? "Verified COS bucket '" + defaultBucket + "' in " + latency + "ms"
                                : "COS bucket '" + defaultBucket + "' not found or access denied",
                        Map.of("region", resolveRegion(endpoint), "bucket", defaultBucket)
                );
            }
            List<Bucket> buckets = client.listBuckets();
            long latency = System.currentTimeMillis() - start;
            return new ConnectionTestResult(
                    true,
                    latency,
                    "Tencent COS (" + resolveRegion(endpoint) + ")",
                    null,
                    "Authenticated to Tencent COS (" + buckets.size() + " buckets) in " + latency + "ms",
                    Map.of("region", resolveRegion(endpoint), "buckets", String.valueOf(buckets.size()))
            );
        } catch (Exception e) {
            return new ConnectionTestResult(false, System.currentTimeMillis() - start, null, null, e.getMessage(), Map.of());
        } finally {
            client.shutdown();
        }
    }

    @Override
    public List<ObjectBucketInfo> listBuckets(ResolvedEndpoint endpoint) {
        COSClient client = createClient(endpoint);
        try {
            String defaultBucket = endpoint.profile().databaseName();
            try {
                return client.listBuckets().stream()
                        .map(b -> new ObjectBucketInfo(
                                b.getName(),
                                b.getLocation(),
                                b.getLocation(),
                                b.getCreationDate() != null ? b.getCreationDate().toInstant() : null
                        ))
                        .toList();
            } catch (Exception e) {
                if (defaultBucket != null && !defaultBucket.isBlank()) {
                    return List.of(new ObjectBucketInfo(defaultBucket.trim(), resolveRegion(endpoint), resolveRegion(endpoint), null));
                }
                throw e;
            }
        } catch (Exception e) {
            throw new LinkHubException("COS_LIST_BUCKETS_ERROR", "Failed to list Tencent COS buckets: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public void createBucket(ResolvedEndpoint endpoint, String bucketName) {
        COSClient client = createClient(endpoint);
        try {
            client.createBucket(bucketName.trim());
        } catch (Exception e) {
            throw new LinkHubException("COS_CREATE_BUCKET_ERROR", "Failed to create COS bucket: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public ObjectListResult listObjects(ResolvedEndpoint endpoint, String bucket, String prefix, String continuationToken, int maxKeys) {
        COSClient client = createClient(endpoint);
        try {
            String cleanPrefix = (prefix == null) ? "" : prefix;
            ListObjectsRequest req = new ListObjectsRequest();
            req.setBucketName(bucket);
            req.setPrefix(cleanPrefix);
            req.setDelimiter("/");
            req.setMaxKeys(Math.max(1, Math.min(maxKeys, 1000)));
            if (continuationToken != null && !continuationToken.isBlank()) {
                req.setMarker(continuationToken);
            }

            ObjectListing listing = client.listObjects(req);
            List<ObjectEntry> entries = new ArrayList<>();
            if (listing.getCommonPrefixes() != null) {
                for (String cp : listing.getCommonPrefixes()) {
                    entries.add(new ObjectEntry(cp, displayName(cp, cleanPrefix), true, 0, null, "FOLDER", null));
                }
            }
            if (listing.getObjectSummaries() != null) {
                for (COSObjectSummary s : listing.getObjectSummaries()) {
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
            return new ObjectListResult(bucket, cleanPrefix, entries, listing.isTruncated(), listing.getNextMarker());
        } catch (Exception e) {
            throw new LinkHubException("COS_LIST_OBJECTS_ERROR", "Failed to list COS objects: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public byte[] getObjectBytes(ResolvedEndpoint endpoint, String bucket, String key, long maxBytes) {
        long limit = Math.max(1024, Math.min(maxBytes, 10 * 1024 * 1024));
        COSClient client = createClient(endpoint);
        try (COSObject obj = client.getObject(bucket, key);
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
            throw new LinkHubException("COS_GET_ERROR", "Failed to read COS object: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public void putObjectBytes(ResolvedEndpoint endpoint, String bucket, String key, byte[] content, String contentType) {
        COSClient client = createClient(endpoint);
        try {
            ObjectMetadata meta = new ObjectMetadata();
            meta.setContentLength(content.length);
            if (contentType != null && !contentType.isBlank()) {
                meta.setContentType(contentType);
            }
            client.putObject(bucket, key, new ByteArrayInputStream(content), meta);
        } catch (Exception e) {
            throw new LinkHubException("COS_PUT_ERROR", "Failed to upload COS object: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public void deleteObject(ResolvedEndpoint endpoint, String bucket, String key) {
        COSClient client = createClient(endpoint);
        try {
            client.deleteObject(bucket, key);
        } catch (Exception e) {
            throw new LinkHubException("COS_DELETE_ERROR", "Failed to delete COS object: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public PresignedUrlResult generatePresignedUrl(ResolvedEndpoint endpoint, String bucket, String key, int expiresInSeconds) {
        int safeExp = Math.max(60, Math.min(expiresInSeconds, 86400));
        COSClient client = createClient(endpoint);
        try {
            Date expiration = Date.from(Instant.now().plusSeconds(safeExp));
            URL url = client.generatePresignedUrl(bucket, key, expiration);
            return new PresignedUrlResult(bucket, key, url.toString(), safeExp);
        } catch (Exception e) {
            throw new LinkHubException("COS_PRESIGN_ERROR", "Failed to generate COS presigned URL: " + e.getMessage(), e);
        } finally {
            client.shutdown();
        }
    }

    @Override
    public void closeConnection(String connectionId) {}

    private COSClient createClient(ResolvedEndpoint endpoint) {
        String secretId = endpoint.profile().username();
        String secretKey = endpoint.secrets().password();
        String stsToken = endpoint.secrets().apiToken();
        if (secretId == null || secretId.isBlank() || secretKey == null || secretKey.isBlank()) {
            throw new LinkHubException("COS_MISSING_CREDENTIALS", "Tencent COS requires SecretId and SecretKey");
        }
        COSCredentials cred = (stsToken != null && !stsToken.isBlank())
                ? new BasicSessionCredentials(secretId, secretKey, stsToken)
                : new BasicCOSCredentials(secretId, secretKey);

        ClientConfig config = new ClientConfig(new Region(resolveRegion(endpoint)));
        config.setHttpProtocol(endpoint.profile().sslEnabled() ? HttpProtocol.https : HttpProtocol.http);
        config.setConnectionTimeout(8_000);
        config.setSocketTimeout(20_000);
        return new COSClient(cred, config);
    }

    private String resolveRegion(ResolvedEndpoint endpoint) {
        String raw = endpoint.effectiveHost().trim();
        if (raw.isEmpty()) return "ap-guangzhou";
        // Allow users to paste either "ap-guangzhou" or "cos.ap-guangzhou.myqcloud.com"
        raw = raw.replace("https://", "").replace("http://", "");
        if (raw.startsWith("cos.") && raw.contains(".myqcloud.com")) {
            return raw.substring(4, raw.indexOf(".myqcloud.com"));
        }
        return raw;
    }

    private String displayName(String fullKey, String prefix) {
        String rel = fullKey.startsWith(prefix) ? fullKey.substring(prefix.length()) : fullKey;
        return rel.endsWith("/") ? rel.substring(0, rel.length() - 1) : rel;
    }
}
