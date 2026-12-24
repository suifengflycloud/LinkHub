package io.linkhub.spi;

import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.model.ConnectionTestResult;
import java.util.Set;

public interface DataSourceDriver {
    Set<DataSourceType> supportedTypes();

    ConnectionTestResult testConnection(ResolvedEndpoint endpoint);

    void closeConnection(String connectionId);
}
