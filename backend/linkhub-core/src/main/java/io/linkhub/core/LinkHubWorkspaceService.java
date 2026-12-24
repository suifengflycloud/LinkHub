package io.linkhub.core;

import io.linkhub.common.enums.SqlRiskLevel;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.exception.SecurityGuardException;
import io.linkhub.common.model.ConnectionProfile;
import io.linkhub.common.model.ConnectionSaveRequest;
import io.linkhub.common.model.ConnectionTestResult;
import io.linkhub.common.model.DatabaseObjectSummary;
import io.linkhub.common.model.NoSqlKeyEntry;
import io.linkhub.common.model.ObjectBucketInfo;
import io.linkhub.common.model.ObjectListResult;
import io.linkhub.common.model.PresignedUrlResult;
import io.linkhub.common.model.QueryExecuteRequest;
import io.linkhub.common.model.QueryResult;
import io.linkhub.common.model.ServerMetrics;
import io.linkhub.common.model.SqlSafetyReport;
import io.linkhub.common.model.SshFileEntry;
import io.linkhub.common.model.TableDetails;
import io.linkhub.common.model.VectorCollectionInfo;
import io.linkhub.common.model.VectorSearchHit;
import io.linkhub.common.model.VectorSearchRequest;
import io.linkhub.security.DataMaskingService;
import io.linkhub.security.SqlSafetyAnalyzer;
import io.linkhub.spi.ResolvedEndpoint;
import io.linkhub.storage.AuditLogRepository;
import io.linkhub.storage.ConnectionRepository;
import io.linkhub.storage.QueryHistoryRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Central service orchestrating all multi-modal operations while enforcing
 * SQL AST guardrails, PII data masking, query history tracking, and tamper-evident audit logging.
 */
@Service
public class LinkHubWorkspaceService {

    private final ConnectionRepository connectionRepository;
    private final QueryHistoryRepository historyRepository;
    private final AuditLogRepository auditLogRepository;
    private final DriverRegistry driverRegistry;
    private final EndpointResolver endpointResolver;
    private final SqlSafetyAnalyzer safetyAnalyzer;
    private final DataMaskingService maskingService;

    public LinkHubWorkspaceService(
            ConnectionRepository connectionRepository,
            QueryHistoryRepository historyRepository,
            AuditLogRepository auditLogRepository,
            DriverRegistry driverRegistry,
            EndpointResolver endpointResolver,
            SqlSafetyAnalyzer safetyAnalyzer,
            DataMaskingService maskingService
    ) {
        this.connectionRepository = connectionRepository;
        this.historyRepository = historyRepository;
        this.auditLogRepository = auditLogRepository;
        this.driverRegistry = driverRegistry;
        this.endpointResolver = endpointResolver;
        this.safetyAnalyzer = safetyAnalyzer;
        this.maskingService = maskingService;
    }

    public List<ConnectionProfile> listConnections() {
        return connectionRepository.findAll();
    }

    public ConnectionProfile saveConnection(ConnectionSaveRequest req) {
        ConnectionProfile saved = connectionRepository.save(req);
        driverRegistry.closeAllForConnection(saved.id());
        auditLogRepository.append(
                "CONNECTION_SAVE",
                saved.id(),
                saved.name(),
                saved.environment().name(),
                SqlRiskLevel.SAFE,
                "Saved " + saved.type().getDisplayName() + " connection profile",
                saved.host() + ":" + saved.port(),
                true,
                0
        );
        return saved;
    }

    public void deleteConnection(String id) {
        ConnectionProfile existing = connectionRepository.findById(id).orElse(null);
        driverRegistry.closeAllForConnection(id);
        connectionRepository.delete(id);
        if (existing != null) {
            auditLogRepository.append(
                    "CONNECTION_DELETE",
                    existing.id(),
                    existing.name(),
                    existing.environment().name(),
                    SqlRiskLevel.MEDIUM,
                    "Deleted connection profile",
                    existing.type().name(),
                    true,
                    0
            );
        }
    }

    public ConnectionProfile toggleReadOnly(String id, boolean readOnly) {
        connectionRepository.updateReadOnly(id, readOnly);
        ConnectionProfile updated = connectionRepository.findById(id)
                .orElseThrow(() -> new LinkHubException("CONNECTION_NOT_FOUND", "Connection not found"));
        auditLogRepository.append(
                "READ_ONLY_TOGGLE",
                updated.id(),
                updated.name(),
                updated.environment().name(),
                readOnly ? SqlRiskLevel.SAFE : SqlRiskLevel.HIGH,
                "Set read-only protection to " + readOnly,
                null,
                true,
                0
        );
        return updated;
    }

    public ConnectionTestResult testConnection(ConnectionSaveRequest req) {
        ResolvedEndpoint endpoint = endpointResolver.resolveTransient(req);
        return driverRegistry.getDriver(endpoint.profile().type()).testConnection(endpoint);
    }

    public ConnectionTestResult testSavedConnection(String id) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(id);
        ConnectionTestResult result = driverRegistry.getDriver(endpoint.profile().type()).testConnection(endpoint);
        if (result.connected()) {
            connectionRepository.updateLastConnected(id);
        }
        return result;
    }

    public List<String> listDatabases(String connectionId) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        List<String> dbs = driverRegistry.getRdbmsDriver(endpoint.profile().type()).listDatabases(endpoint);
        connectionRepository.updateLastConnected(connectionId);
        return dbs;
    }

    public List<DatabaseObjectSummary> listTables(String connectionId, String database, String schema) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getRdbmsDriver(endpoint.profile().type()).listTables(endpoint, database, schema);
    }

    public TableDetails getTableDetails(String connectionId, String database, String schema, String tableName) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getRdbmsDriver(endpoint.profile().type()).getTableDetails(endpoint, database, schema, tableName);
    }

    public SqlSafetyReport inspectSqlSafety(String connectionId, String sql) {
        ConnectionProfile profile = connectionRepository.findById(connectionId)
                .orElseThrow(() -> new LinkHubException("CONNECTION_NOT_FOUND", "Connection not found"));
        return safetyAnalyzer.analyze(sql, profile.environment(), profile.readOnly());
    }

    public QueryResult executeSql(QueryExecuteRequest req) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(req.connectionId());
        ConnectionProfile profile = endpoint.profile();
        SqlSafetyReport report = safetyAnalyzer.analyze(req.sql(), profile.environment(), profile.readOnly());

        if (report.blockedByReadOnly()) {
            auditLogRepository.append(
                    "SQL_BLOCKED_READONLY",
                    profile.id(),
                    profile.name(),
                    profile.environment().name(),
                    SqlRiskLevel.HIGH,
                    "Blocked write operation on Read-Only protected connection",
                    abbreviate(req.sql(), 260),
                    false,
                    0
            );
            throw new SecurityGuardException(
                    "READ_ONLY_BLOCKED",
                    "Connection '" + profile.name() + "' is protected in Read-Only mode. Disable Read-Only guard to run " + report.statementType() + ".",
                    report
            );
        }

        if (report.requiresConfirmation() && !req.confirmedHighRisk()) {
            throw new SecurityGuardException(
                    "HIGH_RISK_CONFIRMATION_REQUIRED",
                    "High-risk SQL detected (" + report.riskLevel() + "). Explicit confirmation is required.",
                    report
            );
        }

        long start = System.currentTimeMillis();
        try {
            QueryResult raw = driverRegistry.getRdbmsDriver(profile.type()).executeQuery(
                    endpoint,
                    req.database(),
                    req.schema(),
                    req.sql(),
                    req.effectiveMaxRows(),
                    req.executionId()
            );
            connectionRepository.updateLastConnected(profile.id());
            QueryResult finalResult = applyMaskingIfEnabled(raw, req.maskSensitiveData(), report);

            historyRepository.record(
                    profile.id(),
                    profile.name(),
                    req.database() != null ? req.database() : profile.databaseName(),
                    req.sql(),
                    report.statementType(),
                    true,
                    finalResult.affectedRows(),
                    finalResult.executionTimeMs(),
                    null
            );

            if (report.writeOperation() || report.riskLevel() != SqlRiskLevel.SAFE) {
                auditLogRepository.append(
                        "SQL_EXECUTE_" + report.statementType(),
                        profile.id(),
                        profile.name(),
                        profile.environment().name(),
                        report.riskLevel(),
                        "Executed " + report.statementType() + " (" + finalResult.affectedRows() + " rows)",
                        abbreviate(req.sql(), 400),
                        true,
                        finalResult.executionTimeMs()
                );
            }
            return finalResult;
        } catch (RuntimeException ex) {
            long elapsed = System.currentTimeMillis() - start;
            historyRepository.record(
                    profile.id(),
                    profile.name(),
                    req.database() != null ? req.database() : profile.databaseName(),
                    req.sql(),
                    report.statementType(),
                    false,
                    0,
                    elapsed,
                    ex.getMessage()
            );
            throw ex;
        }
    }

    public QueryResult explainSql(QueryExecuteRequest req) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(req.connectionId());
        ConnectionProfile profile = endpoint.profile();
        SqlSafetyReport report = safetyAnalyzer.analyze(req.sql(), profile.environment(), profile.readOnly());
        if (report.blockedByReadOnly() || report.writeOperation()) {
            throw new SecurityGuardException(
                    "EXPLAIN_WRITE_BLOCKED",
                    "EXPLAIN only permits read-only SELECT queries to prevent unintended write or chained statement execution.",
                    report
            );
        }
        return driverRegistry.getRdbmsDriver(profile.type()).explainQuery(
                endpoint, req.database(), req.schema(), req.sql(), req.executionId()
        );
    }

    public boolean cancelQuery(String connectionId, String executionId) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getRdbmsDriver(endpoint.profile().type()).cancelQuery(executionId);
    }

    public int updateCell(
            String connectionId,
            String database,
            String schema,
            String tableName,
            String columnName,
            Object newValue,
            Map<String, Object> primaryKeyValues
    ) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        ConnectionProfile profile = endpoint.profile();
        if (profile.readOnly()) {
            throw new LinkHubException("READ_ONLY_BLOCKED", "Inline editing is disabled while Read-Only mode is active.");
        }
        int updated = driverRegistry.getRdbmsDriver(profile.type())
                .updateCell(endpoint, database, schema, tableName, columnName, newValue, primaryKeyValues);
        auditLogRepository.append(
                "CELL_UPDATE",
                profile.id(),
                profile.name(),
                profile.environment().name(),
                SqlRiskLevel.MEDIUM,
                "Updated " + tableName + "." + columnName + " (" + updated + " row)",
                "PK=" + primaryKeyValues,
                true,
                0
        );
        return updated;
    }

    // --- NoSQL (Redis) ---

    public List<NoSqlKeyEntry> scanNoSqlKeys(String connectionId, String pattern, int limit) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getNoSqlDriver(endpoint.profile().type()).scanKeys(endpoint, pattern, limit);
    }

    public NoSqlKeyEntry getNoSqlKeyDetail(String connectionId, String key) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getNoSqlDriver(endpoint.profile().type()).getKeyDetail(endpoint, key);
    }

    public void setNoSqlKeyValue(String connectionId, String key, String value, Long ttl) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        if (endpoint.profile().readOnly()) {
            throw new LinkHubException("READ_ONLY_BLOCKED", "Cannot modify NoSQL key in Read-Only mode");
        }
        driverRegistry.getNoSqlDriver(endpoint.profile().type()).setKeyValue(endpoint, key, value, ttl);
    }

    public boolean deleteNoSqlKey(String connectionId, String key) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        if (endpoint.profile().readOnly()) {
            throw new LinkHubException("READ_ONLY_BLOCKED", "Cannot delete NoSQL key in Read-Only mode");
        }
        return driverRegistry.getNoSqlDriver(endpoint.profile().type()).deleteKey(endpoint, key);
    }

    public String executeNoSqlCommand(String connectionId, String command) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getNoSqlDriver(endpoint.profile().type()).executeCommand(endpoint, command);
    }

    public Map<String, String> getNoSqlServerInfo(String connectionId) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getNoSqlDriver(endpoint.profile().type()).getServerInfo(endpoint);
    }

    // --- Vector DB (Qdrant) ---

    public List<VectorCollectionInfo> listVectorCollections(String connectionId) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getVectorDriver(endpoint.profile().type()).listCollections(endpoint);
    }

    public List<VectorSearchHit> searchVectors(VectorSearchRequest req) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(req.connectionId());
        return driverRegistry.getVectorDriver(endpoint.profile().type()).search(endpoint, req);
    }

    // --- SSH / SFTP ---

    public List<SshFileEntry> listSftpDirectory(String connectionId, String path) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getSshDriver().listDirectory(endpoint, path);
    }

    public byte[] readSftpFile(String connectionId, String path) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getSshDriver().readFile(endpoint, path, 2 * 1024 * 1024);
    }

    public void writeSftpFile(String connectionId, String path, byte[] content) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        if (endpoint.profile().readOnly()) {
            throw new LinkHubException("READ_ONLY_BLOCKED", "SFTP write blocked in Read-Only mode");
        }
        driverRegistry.getSshDriver().writeFile(endpoint, path, content);
        auditLogRepository.append(
                "SFTP_WRITE",
                endpoint.profile().id(),
                endpoint.profile().name(),
                endpoint.profile().environment().name(),
                SqlRiskLevel.MEDIUM,
                "Saved remote file via SFTP: " + path,
                content.length + " bytes",
                true,
                0
        );
    }

    public void makeSftpDirectory(String connectionId, String path) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        if (endpoint.profile().readOnly()) {
            throw new LinkHubException("READ_ONLY_BLOCKED", "SFTP mkdir blocked in Read-Only mode");
        }
        driverRegistry.getSshDriver().makeDirectory(endpoint, path);
    }

    public void deleteSftpPath(String connectionId, String path, boolean directory) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        if (endpoint.profile().readOnly()) {
            throw new LinkHubException("READ_ONLY_BLOCKED", "SFTP delete blocked in Read-Only mode");
        }
        driverRegistry.getSshDriver().deletePath(endpoint, path, directory);
        auditLogRepository.append(
                "SFTP_DELETE",
                endpoint.profile().id(),
                endpoint.profile().name(),
                endpoint.profile().environment().name(),
                SqlRiskLevel.HIGH,
                "Deleted remote path via SFTP: " + path,
                null,
                true,
                0
        );
    }

    public ServerMetrics collectServerMetrics(String connectionId) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getSshDriver().collectMetrics(endpoint);
    }

    // --- Cloud Object Storage (Aliyun OSS / Tencent COS) ---

    public List<ObjectBucketInfo> listObjectBuckets(String connectionId) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        List<ObjectBucketInfo> buckets = driverRegistry.getObjectStorageDriver(endpoint.profile().type()).listBuckets(endpoint);
        connectionRepository.updateLastConnected(connectionId);
        return buckets;
    }

    public void createObjectBucket(String connectionId, String bucketName) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        if (endpoint.profile().readOnly()) {
            throw new LinkHubException("READ_ONLY_BLOCKED", "Creating bucket is blocked while Read-Only mode is active.");
        }
        driverRegistry.getObjectStorageDriver(endpoint.profile().type()).createBucket(endpoint, bucketName);
        auditLogRepository.append(
                "OBJECT_BUCKET_CREATE",
                endpoint.profile().id(),
                endpoint.profile().name(),
                endpoint.profile().environment().name(),
                SqlRiskLevel.MEDIUM,
                "Created object storage bucket: " + bucketName,
                endpoint.profile().type().name(),
                true,
                0
        );
    }

    public ObjectListResult listObjects(String connectionId, String bucket, String prefix, String continuationToken, int maxKeys) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getObjectStorageDriver(endpoint.profile().type())
                .listObjects(endpoint, bucket, prefix, continuationToken, maxKeys);
    }

    public byte[] getObjectBytes(String connectionId, String bucket, String key) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getObjectStorageDriver(endpoint.profile().type())
                .getObjectBytes(endpoint, bucket, key, 4 * 1024 * 1024);
    }

    public void putObjectBytes(String connectionId, String bucket, String key, byte[] content, String contentType) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        if (endpoint.profile().readOnly()) {
            throw new LinkHubException("READ_ONLY_BLOCKED", "Object upload/write blocked in Read-Only mode.");
        }
        driverRegistry.getObjectStorageDriver(endpoint.profile().type())
                .putObjectBytes(endpoint, bucket, key, content, contentType);
        auditLogRepository.append(
                "OBJECT_PUT",
                endpoint.profile().id(),
                endpoint.profile().name(),
                endpoint.profile().environment().name(),
                SqlRiskLevel.MEDIUM,
                "Uploaded object " + bucket + "/" + key,
                content.length + " bytes",
                true,
                0
        );
    }

    public void deleteObject(String connectionId, String bucket, String key) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        if (endpoint.profile().readOnly()) {
            throw new LinkHubException("READ_ONLY_BLOCKED", "Object deletion blocked in Read-Only mode.");
        }
        driverRegistry.getObjectStorageDriver(endpoint.profile().type()).deleteObject(endpoint, bucket, key);
        auditLogRepository.append(
                "OBJECT_DELETE",
                endpoint.profile().id(),
                endpoint.profile().name(),
                endpoint.profile().environment().name(),
                SqlRiskLevel.HIGH,
                "Deleted object " + bucket + "/" + key,
                endpoint.profile().type().name(),
                true,
                0
        );
    }

    public PresignedUrlResult generateObjectPresignedUrl(String connectionId, String bucket, String key, int expiresInSeconds) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
        return driverRegistry.getObjectStorageDriver(endpoint.profile().type())
                .generatePresignedUrl(endpoint, bucket, key, expiresInSeconds);
    }

    private QueryResult applyMaskingIfEnabled(QueryResult raw, boolean maskEnabled, SqlSafetyReport report) {
        if (!maskEnabled || raw.columns().isEmpty()) {
            return new QueryResult(
                    raw.executionId(), raw.statementType(), raw.columns(), raw.rows(),
                    raw.affectedRows(), raw.hasMoreRows(), false,
                    raw.executionTimeMs(), raw.fetchTimeMs(), report, raw.message()
            );
        }
        List<QueryResult.ColumnInfo> maskedCols = new ArrayList<>(raw.columns().size());
        boolean[] sensitiveFlags = new boolean[raw.columns().size()];
        boolean anyMasked = false;
        for (int i = 0; i < raw.columns().size(); i++) {
            QueryResult.ColumnInfo c = raw.columns().get(i);
            boolean sensitive = maskingService.isSensitiveColumn(c.label()) || maskingService.isSensitiveColumn(c.name());
            sensitiveFlags[i] = sensitive;
            if (sensitive) anyMasked = true;
            maskedCols.add(new QueryResult.ColumnInfo(
                    c.name(), c.label(), c.typeName(), c.jdbcType(), c.nullable(), c.primaryKey(), sensitive
            ));
        }

        List<List<Object>> maskedRows = new ArrayList<>(raw.rows().size());
        for (List<Object> row : raw.rows()) {
            List<Object> newRow = new ArrayList<>(row.size());
            for (int i = 0; i < row.size(); i++) {
                if (sensitiveFlags[i]) {
                    newRow.add(maskingService.maskValue(maskedCols.get(i).label(), row.get(i)));
                } else {
                    newRow.add(row.get(i));
                }
            }
            maskedRows.add(newRow);
        }

        return new QueryResult(
                raw.executionId(), raw.statementType(), maskedCols, maskedRows,
                raw.affectedRows(), raw.hasMoreRows(), anyMasked,
                raw.executionTimeMs(), raw.fetchTimeMs(), report, raw.message()
        );
    }

    private String abbreviate(String s, int maxLen) {
        if (s == null) return "";
        String singleLine = s.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= maxLen ? singleLine : singleLine.substring(0, maxLen) + "...";
    }
}
