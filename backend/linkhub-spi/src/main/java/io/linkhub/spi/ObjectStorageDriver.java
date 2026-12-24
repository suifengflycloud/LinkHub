package io.linkhub.spi;

import io.linkhub.common.model.ObjectBucketInfo;
import io.linkhub.common.model.ObjectListResult;
import io.linkhub.common.model.PresignedUrlResult;
import java.util.List;

public interface ObjectStorageDriver extends DataSourceDriver {

    List<ObjectBucketInfo> listBuckets(ResolvedEndpoint endpoint);

    void createBucket(ResolvedEndpoint endpoint, String bucketName);

    ObjectListResult listObjects(
            ResolvedEndpoint endpoint,
            String bucket,
            String prefix,
            String continuationToken,
            int maxKeys
    );

    byte[] getObjectBytes(ResolvedEndpoint endpoint, String bucket, String key, long maxBytes);

    void putObjectBytes(ResolvedEndpoint endpoint, String bucket, String key, byte[] content, String contentType);

    void deleteObject(ResolvedEndpoint endpoint, String bucket, String key);

    PresignedUrlResult generatePresignedUrl(
            ResolvedEndpoint endpoint,
            String bucket,
            String key,
            int expiresInSeconds
    );
}
