import type {
  ApiResponse,
  AuditLogEntry,
  ConnectionProfile,
  ConnectionSaveRequest,
  ConnectionTestResult,
  DataImportResult,
  DatabaseObjectSummary,
  ErDiagramModel,
  ExplainPlanTree,
  GlobalSearchHit,
  NoSqlKeyEntry,
  ObjectBucketInfo,
  ObjectListResult,
  PresignedUrlResult,
  QueryHistoryEntry,
  QueryResult,
  SavedScript,
  SchemaDiffReport,
  ServerMetrics,
  SqlSafetyReport,
  SshFileEntry,
  SystemHealth,
  TableDetails,
  VaultStatus,
  VectorCollectionInfo,
  VectorProjectionResult,
  VectorSearchHit,
} from '../types/linkhub';

interface TauriBackendConfig {
  base_url: string;
  ws_url: string;
  session_token: string;
  ready?: boolean;
  startup_error?: string | null;
  log_path?: string | null;
}

let sessionToken: string | null = null;
let apiBase = '';
let wsBase = '';
let engineReady = false;
let initPromise: Promise<void> | null = null;

declare global {
  interface Window {
    __TAURI_INTERNALS__?: {
      invoke?: <T>(cmd: string, args?: Record<string, unknown>) => Promise<T>;
    };
  }
}

export class ApiError extends Error {
  code: string;
  data?: unknown;
  status: number;

  constructor(code: string, message: string, status: number, data?: unknown) {
    super(message);
    this.code = code;
    this.status = status;
    this.data = data;
  }
}

async function queryTauriBackendConfig(): Promise<TauriBackendConfig | null> {
  if (!window.__TAURI_INTERNALS__?.invoke) return null;
  try {
    return await window.__TAURI_INTERNALS__.invoke<TauriBackendConfig>('get_backend_config');
  } catch {
    return null;
  }
}

export async function initializeClientSession(): Promise<void> {
  if (sessionToken && engineReady) return;
  if (initPromise) return initPromise;

  initPromise = (async () => {
    // 1. Desktop Tauri 2 IPC Sidecar handshake (production path)
    if (window.__TAURI_INTERNALS__?.invoke) {
      const deadline = Date.now() + 45_000;
      while (Date.now() < deadline) {
        const cfg = await queryTauriBackendConfig();
        if (!cfg) break;

        apiBase = cfg.base_url;
        wsBase = cfg.ws_url;
        if (cfg.session_token) {
          sessionToken = cfg.session_token;
        }
        if (cfg.startup_error) {
          engineReady = false;
          throw new ApiError(
            'ENGINE_START_FAILED',
            `本地 Java 引擎启动失败：${cfg.startup_error}${cfg.log_path ? `（日志：${cfg.log_path}）` : ''}`,
            503
          );
        }
        if (cfg.ready && cfg.session_token) {
          engineReady = true;
          return;
        }
        await new Promise((r) => setTimeout(r, 300));
      }
      if (sessionToken) {
        engineReady = true;
        return;
      }
      throw new ApiError(
        'ENGINE_TIMEOUT',
        '本地 Java 引擎启动超时，请检查 ~/.linkhub/logs/engine.log 并重试。',
        503
      );
    }

    // 2. Local browser dev preview handshake
    const res = await fetch('/api/v1/system/dev-bootstrap');
    const json = (await res.json()) as ApiResponse<{ token: string; devMode: boolean }>;
    if (json.success && json.data?.token) {
      sessionToken = json.data.token;
      engineReady = true;
      const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
      wsBase = `${proto}//${window.location.host}`;
    }
  })().finally(() => {
    initPromise = null;
  });

  return initPromise;
}

export function getWebSocketSshUrl(connectionId: string, cols: number, rows: number): string {
  const base = wsBase || `${window.location.protocol === 'https:' ? 'wss:' : 'ws:'}//${window.location.host}`;
  const params = new URLSearchParams({
    connectionId,
    cols: String(cols),
    rows: String(rows),
    token: sessionToken || '',
  });
  return `${base}/ws/ssh?${params.toString()}`;
}

async function fetchWithColdStartRetry(url: string, init: RequestInit): Promise<Response> {
  let lastError: unknown;
  for (let attempt = 0; attempt < 5; attempt++) {
    try {
      return await fetch(url, init);
    } catch (err) {
      lastError = err;
      if (attempt < 4) {
        await new Promise((r) => setTimeout(r, 400 * (attempt + 1)));
      }
    }
  }
  const cfg = await queryTauriBackendConfig();
  if (cfg?.startup_error) {
    throw new ApiError(
      'ENGINE_START_FAILED',
      `本地 Java 引擎异常：${cfg.startup_error}${cfg.log_path ? `（日志：${cfg.log_path}）` : ''}`,
      503
    );
  }
  throw new ApiError(
    'ENGINE_UNREACHABLE',
    `无法连接本地 LinkHub 引擎 (${apiBase || 'localhost'})${cfg?.log_path ? `，请查看日志：${cfg.log_path}` : ''}`,
    503,
    lastError
  );
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  if (!sessionToken || !engineReady) {
    await initializeClientSession();
  }
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...(init?.headers as Record<string, string> | undefined),
  };
  if (sessionToken) {
    headers['X-LinkHub-Token'] = sessionToken;
  }

  const response = await fetchWithColdStartRetry(`${apiBase}${path}`, {
    ...init,
    headers,
  });

  const rawText = await response.text();
  let payload: ApiResponse<T> | null = null;
  try {
    payload = rawText ? (JSON.parse(rawText) as ApiResponse<T>) : null;
  } catch {
    throw new ApiError('NON_JSON_RESPONSE', rawText.slice(0, 200) || `HTTP ${response.status}`, response.status);
  }
  if (!response.ok || !payload || !payload.success) {
    throw new ApiError(
      payload?.code || 'HTTP_ERROR',
      payload?.message || `Request failed (${response.status})`,
      response.status,
      payload?.data
    );
  }
  return payload.data;
}

export const api = {
  // System & Security
  getHealth: () => request<SystemHealth>('/api/v1/system/health'),
  getVaultStatus: () => request<VaultStatus>('/api/v1/vault/status'),
  lockVault: () => request<VaultStatus>('/api/v1/vault/lock', { method: 'POST' }),
  unlockVault: (passphrase?: string) =>
    request<VaultStatus>('/api/v1/vault/unlock', {
      method: 'POST',
      body: JSON.stringify({ passphrase: passphrase || '' }),
    }),
  setVaultPassphrase: (passphrase: string, autoLockMinutes: number) =>
    request<VaultStatus>('/api/v1/vault/passphrase', {
      method: 'POST',
      body: JSON.stringify({ passphrase, autoLockMinutes }),
    }),
  getAuditLogs: (limit = 100) =>
    request<{ chainIntact: boolean; entries: AuditLogEntry[] }>(`/api/v1/audit?limit=${limit}`),
  globalSearch: (q: string) =>
    request<GlobalSearchHit[]>(`/api/v1/search?q=${encodeURIComponent(q)}&limit=12`),

  // Connections
  listConnections: () => request<ConnectionProfile[]>('/api/v1/connections'),
  saveConnection: (req: ConnectionSaveRequest) =>
    request<ConnectionProfile>('/api/v1/connections', {
      method: 'POST',
      body: JSON.stringify(req),
    }),
  deleteConnection: (id: string) =>
    request<void>(`/api/v1/connections/${id}`, { method: 'DELETE' }),
  toggleReadOnly: (id: string, readOnly: boolean) =>
    request<ConnectionProfile>(`/api/v1/connections/${id}/read-only`, {
      method: 'PATCH',
      body: JSON.stringify({ readOnly }),
    }),
  testTransientConnection: (req: ConnectionSaveRequest) =>
    request<ConnectionTestResult>('/api/v1/connections/test', {
      method: 'POST',
      body: JSON.stringify(req),
    }),
  testSavedConnection: (id: string) =>
    request<ConnectionTestResult>(`/api/v1/connections/${id}/test`, { method: 'POST' }),

  // RDBMS
  listDatabases: (connectionId: string) =>
    request<string[]>(`/api/v1/rdbms/${connectionId}/databases`),
  listTables: (connectionId: string, database?: string, schema?: string) => {
    const params = new URLSearchParams();
    if (database) params.set('database', database);
    if (schema) params.set('schema', schema);
    return request<DatabaseObjectSummary[]>(`/api/v1/rdbms/${connectionId}/tables?${params.toString()}`);
  },
  getTableDetails: (connectionId: string, tableName: string, database?: string, schema?: string) => {
    const params = new URLSearchParams();
    if (database) params.set('database', database);
    if (schema) params.set('schema', schema);
    return request<TableDetails>(
      `/api/v1/rdbms/${connectionId}/tables/${encodeURIComponent(tableName)}?${params.toString()}`
    );
  },
  checkSqlSafety: (connectionId: string, sql: string) =>
    request<SqlSafetyReport>('/api/v1/rdbms/safety-check', {
      method: 'POST',
      body: JSON.stringify({ connectionId, sql }),
    }),
  executeQuery: (payload: {
    connectionId: string;
    database?: string;
    schema?: string;
    sql: string;
    maxRows?: number;
    maskSensitiveData?: boolean;
    confirmedHighRisk?: boolean;
    executionId?: string;
  }) =>
    request<QueryResult>('/api/v1/rdbms/query', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  explainQuery: (payload: {
    connectionId: string;
    database?: string;
    schema?: string;
    sql: string;
    executionId?: string;
  }) =>
    request<QueryResult>('/api/v1/rdbms/explain', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  cancelQuery: (connectionId: string, executionId: string) =>
    request<{ cancelled: boolean }>(`/api/v1/rdbms/${connectionId}/cancel/${executionId}`, {
      method: 'POST',
    }),
  updateCell: (
    connectionId: string,
    payload: {
      database?: string;
      schema?: string;
      tableName: string;
      columnName: string;
      newValue: unknown;
      primaryKeyValues: Record<string, unknown>;
    }
  ) =>
    request<{ updatedRows: number }>(`/api/v1/rdbms/${connectionId}/cell-update`, {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  // NoSQL
  scanNoSqlKeys: (connectionId: string, pattern = '*', limit = 200) =>
    request<NoSqlKeyEntry[]>(
      `/api/v1/nosql/${connectionId}/keys?pattern=${encodeURIComponent(pattern)}&limit=${limit}`
    ),
  getNoSqlKey: (connectionId: string, key: string) =>
    request<NoSqlKeyEntry>(`/api/v1/nosql/${connectionId}/key?key=${encodeURIComponent(key)}`),
  setNoSqlKey: (connectionId: string, key: string, value: string, ttlSeconds?: number | null) =>
    request<void>(`/api/v1/nosql/${connectionId}/key`, {
      method: 'POST',
      body: JSON.stringify({ key, value, ttlSeconds }),
    }),
  deleteNoSqlKey: (connectionId: string, key: string) =>
    request<{ deleted: boolean }>(`/api/v1/nosql/${connectionId}/key?key=${encodeURIComponent(key)}`, {
      method: 'DELETE',
    }),
  execNoSqlCommand: (connectionId: string, command: string) =>
    request<{ output: string }>(`/api/v1/nosql/${connectionId}/command`, {
      method: 'POST',
      body: JSON.stringify({ command }),
    }),
  getNoSqlInfo: (connectionId: string) =>
    request<Record<string, string>>(`/api/v1/nosql/${connectionId}/info`),

  // Vector DB
  listVectorCollections: (connectionId: string) =>
    request<VectorCollectionInfo[]>(`/api/v1/vector/${connectionId}/collections`),
  searchVectors: (payload: {
    connectionId: string;
    collectionName: string;
    vector: number[];
    topK: number;
    withPayload: boolean;
    withVector: boolean;
  }) =>
    request<VectorSearchHit[]>('/api/v1/vector/search', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  // SSH / SFTP
  listSftpDir: (connectionId: string, path = '.') =>
    request<SshFileEntry[]>(`/api/v1/ssh/${connectionId}/sftp/list?path=${encodeURIComponent(path)}`),
  readSftpFile: (connectionId: string, path: string) =>
    request<{ path: string; content: string }>(
      `/api/v1/ssh/${connectionId}/sftp/file?path=${encodeURIComponent(path)}`
    ),
  writeSftpFile: (connectionId: string, path: string, content: string) =>
    request<void>(`/api/v1/ssh/${connectionId}/sftp/file`, {
      method: 'POST',
      body: JSON.stringify({ path, content }),
    }),
  mkdirSftp: (connectionId: string, path: string) =>
    request<void>(`/api/v1/ssh/${connectionId}/sftp/mkdir`, {
      method: 'POST',
      body: JSON.stringify({ path }),
    }),
  deleteSftp: (connectionId: string, path: string, directory: boolean) =>
    request<void>(
      `/api/v1/ssh/${connectionId}/sftp?path=${encodeURIComponent(path)}&directory=${directory}`,
      { method: 'DELETE' }
    ),
  getServerMetrics: (connectionId: string) =>
    request<ServerMetrics>(`/api/v1/ssh/${connectionId}/metrics`),

  // Cloud Object Storage (Aliyun OSS & Tencent COS)
  listObjectBuckets: (connectionId: string) =>
    request<ObjectBucketInfo[]>(`/api/v1/storage/${connectionId}/buckets`),
  createObjectBucket: (connectionId: string, bucket: string) =>
    request<void>(`/api/v1/storage/${connectionId}/buckets`, {
      method: 'POST',
      body: JSON.stringify({ bucket }),
    }),
  listObjects: (connectionId: string, bucket: string, prefix = '', continuationToken?: string) => {
    const params = new URLSearchParams({ bucket, prefix, maxKeys: '200' });
    if (continuationToken) params.set('continuationToken', continuationToken);
    return request<ObjectListResult>(`/api/v1/storage/${connectionId}/objects?${params.toString()}`);
  },
  previewObject: (connectionId: string, bucket: string, key: string) =>
    request<{
      bucket: string;
      key: string;
      kind: 'text' | 'image';
      mimeType?: string;
      size: number;
      content?: string;
      base64?: string;
    }>(
      `/api/v1/storage/${connectionId}/object/preview?bucket=${encodeURIComponent(bucket)}&key=${encodeURIComponent(key)}`
    ),
  saveTextObject: (connectionId: string, bucket: string, key: string, content: string, contentType?: string) =>
    request<void>(`/api/v1/storage/${connectionId}/object/text`, {
      method: 'POST',
      body: JSON.stringify({ bucket, key, content, contentType: contentType || 'text/plain; charset=utf-8' }),
    }),
  uploadObjectFile: async (connectionId: string, bucket: string, key: string, file: File) => {
    await initializeClientSession();
    const form = new FormData();
    form.append('bucket', bucket);
    form.append('key', key);
    form.append('file', file);
    const headers: Record<string, string> = {};
    if (sessionToken) headers['X-LinkHub-Token'] = sessionToken;
    const res = await fetch(`${apiBase}/api/v1/storage/${connectionId}/object/upload`, {
      method: 'POST',
      headers,
      body: form,
    });
    const payload = (await res.json()) as ApiResponse<{ bucket: string; key: string; size: number }>;
    if (!res.ok || !payload.success) {
      throw new ApiError(payload.code || 'UPLOAD_ERROR', payload.message || 'Upload failed', res.status);
    }
    return payload.data;
  },
  deleteObject: (connectionId: string, bucket: string, key: string) =>
    request<void>(
      `/api/v1/storage/${connectionId}/object?bucket=${encodeURIComponent(bucket)}&key=${encodeURIComponent(key)}`,
      { method: 'DELETE' }
    ),
  presignObject: (connectionId: string, bucket: string, key: string, expiresInSeconds = 900) =>
    request<PresignedUrlResult>(
      `/api/v1/storage/${connectionId}/object/presign?bucket=${encodeURIComponent(bucket)}&key=${encodeURIComponent(key)}&expiresInSeconds=${expiresInSeconds}`
    ),

  // Scripts & History
  listScripts: () => request<SavedScript[]>('/api/v1/scripts'),
  saveScript: (payload: {
    id?: string;
    title: string;
    folder?: string;
    connectionId?: string | null;
    dialect?: string;
    content: string;
    description?: string;
  }) =>
    request<SavedScript>('/api/v1/scripts', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  deleteScript: (id: string) => request<void>(`/api/v1/scripts/${id}`, { method: 'DELETE' }),
  listHistory: (connectionId?: string, limit = 100) => {
    const params = new URLSearchParams({ limit: String(limit) });
    if (connectionId) params.set('connectionId', connectionId);
    return request<QueryHistoryEntry[]>(`/api/v1/history?${params.toString()}`);
  },

  // Phase 3: ER Diagram, Schema Diff, Visual EXPLAIN Tree, Vector 2D PCA & Batch Transfer
  getErDiagram: (connectionId: string, database?: string, schema?: string) => {
    const params = new URLSearchParams();
    if (database) params.set('database', database);
    if (schema) params.set('schema', schema);
    return request<ErDiagramModel>(`/api/v1/rdbms/${connectionId}/er-diagram?${params.toString()}`);
  },
  compareSchemas: (payload: {
    sourceConnectionId: string;
    sourceDatabase?: string;
    sourceSchema?: string;
    targetConnectionId: string;
    targetDatabase?: string;
    targetSchema?: string;
  }) =>
    request<SchemaDiffReport>('/api/v1/rdbms/diff', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  getExplainTree: (payload: {
    connectionId: string;
    database?: string;
    schema?: string;
    sql: string;
  }) =>
    request<ExplainPlanTree>('/api/v1/rdbms/explain-tree', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  projectVectors: (queryVector: number[], hits: VectorSearchHit[]) =>
    request<VectorProjectionResult>('/api/v1/vector/project', {
      method: 'POST',
      body: JSON.stringify({ queryVector, hits }),
    }),
  exportTableFile: async (params: {
    connectionId: string;
    tableName: string;
    database?: string;
    schema?: string;
    format: 'csv' | 'json' | 'sql';
    maxRows: number;
    maskSensitiveData: boolean;
  }) => {
    await initializeClientSession();
    const qs = new URLSearchParams({
      tableName: params.tableName,
      format: params.format,
      maxRows: String(params.maxRows),
      maskSensitiveData: String(params.maskSensitiveData),
    });
    if (params.database) qs.set('database', params.database);
    if (params.schema) qs.set('schema', params.schema);
    const headers: Record<string, string> = {};
    if (sessionToken) headers['X-LinkHub-Token'] = sessionToken;
    const res = await fetch(`${apiBase}/api/v1/transfer/${params.connectionId}/export?${qs.toString()}`, {
      headers,
    });
    if (!res.ok) {
      const txt = await res.text();
      throw new ApiError('EXPORT_ERROR', txt || `Export failed (${res.status})`, res.status);
    }
    const blob = await res.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `${params.tableName}.${params.format}`;
    a.click();
    URL.revokeObjectURL(url);
  },
  importTableFile: async (params: {
    connectionId: string;
    tableName: string;
    database?: string;
    schema?: string;
    format: 'csv' | 'json';
    file: File;
  }) => {
    await initializeClientSession();
    const form = new FormData();
    form.append('tableName', params.tableName);
    if (params.database) form.append('database', params.database);
    if (params.schema) form.append('schema', params.schema);
    form.append('format', params.format);
    form.append('file', params.file);
    const headers: Record<string, string> = {};
    if (sessionToken) headers['X-LinkHub-Token'] = sessionToken;
    const res = await fetch(`${apiBase}/api/v1/transfer/${params.connectionId}/import`, {
      method: 'POST',
      headers,
      body: form,
    });
    const payload = (await res.json()) as ApiResponse<DataImportResult>;
    if (!res.ok || !payload.success) {
      throw new ApiError(payload.code || 'IMPORT_ERROR', payload.message || 'Import failed', res.status);
    }
    return payload.data;
  },
};
