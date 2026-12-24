export type DataSourceCategory = 'RDBMS' | 'NOSQL' | 'VECTOR' | 'SSH' | 'OBJECT_STORAGE';

export type DataSourceType =
  | 'MYSQL'
  | 'POSTGRESQL'
  | 'SQLITE'
  | 'ORACLE'
  | 'SQLSERVER'
  | 'CLICKHOUSE'
  | 'DAMENG'
  | 'OCEANBASE'
  | 'TIDB'
  | 'KINGBASE'
  | 'REDIS'
  | 'MONGODB'
  | 'ELASTICSEARCH'
  | 'MILVUS'
  | 'QDRANT'
  | 'PGVECTOR'
  | 'SSH'
  | 'ALIYUN_OSS'
  | 'TENCENT_COS';

export type EnvironmentTag = 'DEV' | 'TEST' | 'STAGING' | 'PROD';

export type SqlRiskLevel = 'SAFE' | 'MEDIUM' | 'HIGH' | 'CRITICAL';

export interface ApiResponse<T> {
  success: boolean;
  code: string;
  message: string | null;
  data: T;
  timestamp: number;
}

export interface ConnectionProfile {
  id: string;
  name: string;
  groupName: string;
  category: DataSourceCategory;
  type: DataSourceType;
  environment: EnvironmentTag;
  host: string;
  port: number;
  databaseName: string;
  username: string;
  hasPassword: boolean;
  hasPrivateKey: boolean;
  sslEnabled: boolean;
  readOnly: boolean;
  sshTunnelId: string | null;
  colorTag: string | null;
  notes: string | null;
  extraOptions: Record<string, string>;
  createdAt: string;
  updatedAt: string;
  lastConnectedAt: string | null;
}

export interface ConnectionSaveRequest {
  id?: string | null;
  name: string;
  groupName: string;
  type: DataSourceType;
  environment: EnvironmentTag;
  host: string;
  port?: number | null;
  databaseName: string;
  username: string;
  password?: string;
  privateKey?: string;
  privateKeyPassphrase?: string;
  apiToken?: string;
  sslEnabled: boolean;
  readOnly: boolean;
  sshTunnelId?: string | null;
  colorTag?: string | null;
  notes?: string | null;
  extraOptions?: Record<string, string>;
}

export interface ConnectionTestResult {
  connected: boolean;
  latencyMs: number;
  serverVersion: string | null;
  hostFingerprint: string | null;
  message: string;
  metadata: Record<string, string>;
}

export interface DatabaseObjectSummary {
  name: string;
  type: string;
  schema: string | null;
  rowCount: number | null;
  comment: string | null;
}

export interface TableDetails {
  database: string;
  schema: string;
  tableName: string;
  tableType: string;
  comment: string | null;
  estimatedRows: number | null;
  columns: {
    name: string;
    typeName: string;
    size: number;
    decimalDigits: number;
    nullable: boolean;
    primaryKey: boolean;
    autoIncrement: boolean;
    defaultValue: string | null;
    comment: string | null;
  }[];
  indexes: {
    name: string;
    unique: boolean;
    columns: string[];
    type: string;
  }[];
  foreignKeys: {
    name: string | null;
    columnName: string;
    referencedTable: string;
    referencedColumn: string;
    updateRule: string;
    deleteRule: string;
  }[];
  ddl: string;
}

export interface SqlSafetyReport {
  riskLevel: SqlRiskLevel;
  statementType: string;
  writeOperation: boolean;
  requiresConfirmation: boolean;
  blockedByReadOnly: boolean;
  warnings: string[];
  affectedTables: string[];
}

export interface QueryResult {
  executionId: string;
  statementType: string;
  columns: {
    name: string;
    label: string;
    typeName: string;
    jdbcType: number;
    nullable: boolean;
    primaryKey: boolean;
    masked: boolean;
  }[];
  rows: (string | number | boolean | null)[][];
  affectedRows: number;
  hasMoreRows: boolean;
  masked: boolean;
  executionTimeMs: number;
  fetchTimeMs: number;
  safetyReport: SqlSafetyReport | null;
  message: string | null;
}

export interface VaultStatus {
  initialized: boolean;
  unlocked: boolean;
  customPassphraseSet: boolean;
  cipherSuite: string;
  kdfAlgorithm: string;
  autoLockMinutes: number;
}

export interface AuditLogEntry {
  id: number;
  action: string;
  connectionId: string | null;
  connectionName: string | null;
  environment: string | null;
  riskLevel: SqlRiskLevel;
  summary: string;
  detail: string | null;
  success: boolean;
  durationMs: number;
  prevHash: string;
  entryHash: string;
  createdAt: string;
}

export interface QueryHistoryEntry {
  id: number;
  connectionId: string;
  connectionName: string;
  databaseName: string | null;
  sqlText: string;
  statementType: string;
  success: boolean;
  rowCount: number;
  executionTimeMs: number;
  errorMessage: string | null;
  executedAt: string;
}

export interface SavedScript {
  id: string;
  title: string;
  folder: string;
  connectionId: string | null;
  dialect: string;
  content: string;
  description: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface GlobalSearchHit {
  id: string;
  kind: 'CONNECTION' | 'SCRIPT' | 'HISTORY';
  title: string;
  subtitle: string;
  connectionId: string | null;
  snippet: string;
}

export interface SshFileEntry {
  name: string;
  path: string;
  directory: boolean;
  symlink: boolean;
  size: number;
  permissions: string;
  owner: string;
  group: string;
  modifiedAtEpochMs: number;
}

export interface ServerMetrics {
  hostname: string;
  osInfo: string;
  kernel: string;
  uptime: string;
  cpuUsagePercent: number;
  load1m: number;
  load5m: number;
  load15m: number;
  memoryTotalMb: number;
  memoryUsedMb: number;
  diskUsagePercent: number;
  diskSummary: string;
}

export interface NoSqlKeyEntry {
  key: string;
  type: string;
  ttlSeconds: number;
  memoryBytes: number | null;
  value: unknown;
}

export interface VectorCollectionInfo {
  name: string;
  pointsCount: number;
  vectorDimension: number;
  distanceMetric: string;
  status: string;
  metadata: Record<string, unknown>;
}

export interface VectorSearchHit {
  id: string;
  score: number;
  payload: Record<string, unknown>;
  vector: number[] | null;
}

export interface ObjectBucketInfo {
  name: string;
  region: string | null;
  location: string | null;
  creationDate: string | null;
}

export interface ObjectEntry {
  key: string;
  name: string;
  folder: boolean;
  size: number;
  etag: string | null;
  storageClass: string | null;
  lastModified: string | null;
}

export interface ObjectListResult {
  bucket: string;
  prefix: string;
  entries: ObjectEntry[];
  truncated: boolean;
  nextContinuationToken: string | null;
}

export interface PresignedUrlResult {
  bucket: string;
  key: string;
  url: string;
  expiresInSeconds: number;
}

export interface ErTableNode {
  id: string;
  tableName: string;
  tableType: string;
  estimatedRows: number | null;
  x: number;
  y: number;
  columns: TableDetails['columns'];
}

export interface ErRelationEdge {
  id: string;
  sourceTable: string;
  sourceColumn: string;
  targetTable: string;
  targetColumn: string;
  constraintName: string | null;
}

export interface ErDiagramModel {
  connectionId: string;
  database: string;
  schema: string;
  tables: ErTableNode[];
  relationships: ErRelationEdge[];
}

export interface SchemaDiffReport {
  sourceLabel: string;
  targetLabel: string;
  summary: {
    addedTables: number;
    removedTables: number;
    modifiedTables: number;
    identicalTables: number;
  };
  tableDiffs: {
    tableName: string;
    status: 'ADDED' | 'REMOVED' | 'MODIFIED' | 'IDENTICAL';
    columnDiffs: {
      columnName: string;
      status: 'ADDED' | 'REMOVED' | 'MODIFIED';
      sourceSpec: string | null;
      targetSpec: string | null;
    }[];
    indexChanges: string[];
    suggestedSql: string;
  }[];
  migrationSql: string;
}

export interface ExplainPlanNode {
  id: string;
  operation: string;
  relation: string | null;
  accessType: 'INDEX' | 'FULL_SCAN' | 'JOIN' | 'SORT' | 'FILTER' | 'OTHER';
  indexName: string | null;
  estimatedCost: number | null;
  estimatedRows: number | null;
  detail: string;
  warning: string | null;
  children: ExplainPlanNode[];
}

export interface ExplainPlanTree {
  dialect: string;
  hasFullTableScan: boolean;
  recommendations: string[];
  roots: ExplainPlanNode[];
  rawOutput: string;
}

export interface VectorProjectionResult {
  method: string;
  originalDimension: number;
  varianceExplainedPct: number;
  points: {
    id: string;
    isQuery: boolean;
    x: number;
    y: number;
    score: number;
    payload: Record<string, unknown>;
  }[];
}

export interface DataImportResult {
  tableName: string;
  totalRowsParsed: number;
  insertedRows: number;
  durationMs: number;
  columnsMapped: string[];
}

export interface SystemHealth {
  status: string;
  engine: string;
  javaVersion: string;
  heapUsedMb: number;
  heapMaxMb: number;
  uptimeMs: number;
  vault: VaultStatus;
}

export type TabKind =
  | 'sql'
  | 'table-structure'
  | 'ssh'
  | 'nosql'
  | 'vector'
  | 'object-storage'
  | 'er-diagram'
  | 'schema-diff';

export interface WorkspaceTab {
  id: string;
  kind: TabKind;
  title: string;
  connectionId: string;
  database?: string;
  schema?: string;
  tableName?: string;
  sql?: string;
  scriptId?: string;
}
