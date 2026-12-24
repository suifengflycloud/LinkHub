package io.linkhub.spi;

import io.linkhub.common.model.VectorCollectionInfo;
import io.linkhub.common.model.VectorSearchHit;
import io.linkhub.common.model.VectorSearchRequest;
import java.util.List;

public interface VectorDriver extends DataSourceDriver {

    List<VectorCollectionInfo> listCollections(ResolvedEndpoint endpoint);

    VectorCollectionInfo describeCollection(ResolvedEndpoint endpoint, String collectionName);

    List<VectorSearchHit> search(ResolvedEndpoint endpoint, VectorSearchRequest request);
}
