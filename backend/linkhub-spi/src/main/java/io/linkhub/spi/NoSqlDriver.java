package io.linkhub.spi;

import io.linkhub.common.model.NoSqlKeyEntry;
import java.util.List;
import java.util.Map;

public interface NoSqlDriver extends DataSourceDriver {

    List<NoSqlKeyEntry> scanKeys(ResolvedEndpoint endpoint, String pattern, int limit);

    NoSqlKeyEntry getKeyDetail(ResolvedEndpoint endpoint, String key);

    void setKeyValue(ResolvedEndpoint endpoint, String key, String value, Long ttlSeconds);

    boolean deleteKey(ResolvedEndpoint endpoint, String key);

    String executeCommand(ResolvedEndpoint endpoint, String command);

    Map<String, String> getServerInfo(ResolvedEndpoint endpoint);
}
