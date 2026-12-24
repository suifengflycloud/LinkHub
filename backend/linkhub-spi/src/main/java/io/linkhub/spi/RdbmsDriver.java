package io.linkhub.spi;

import io.linkhub.common.model.DatabaseObjectSummary;
import io.linkhub.common.model.QueryResult;
import io.linkhub.common.model.TableDetails;
import java.util.List;
import java.util.Map;

public interface RdbmsDriver extends DataSourceDriver {

    List<String> listDatabases(ResolvedEndpoint endpoint);

    List<DatabaseObjectSummary> listTables(ResolvedEndpoint endpoint, String database, String schema);

    TableDetails getTableDetails(ResolvedEndpoint endpoint, String database, String schema, String tableName);

    QueryResult executeQuery(
            ResolvedEndpoint endpoint,
            String database,
            String schema,
            String sql,
            int maxRows,
            String executionId
    );

    QueryResult explainQuery(
            ResolvedEndpoint endpoint,
            String database,
            String schema,
            String sql,
            String executionId
    );

    boolean cancelQuery(String executionId);

    int updateCell(
            ResolvedEndpoint endpoint,
            String database,
            String schema,
            String tableName,
            String columnName,
            Object newValue,
            Map<String, Object> primaryKeyValues
    );

    int insertBatch(
            ResolvedEndpoint endpoint,
            String database,
            String schema,
            String tableName,
            List<String> columns,
            List<List<Object>> rows
    );
}
