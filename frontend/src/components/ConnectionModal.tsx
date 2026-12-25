import { useEffect, useState } from 'react';
import {
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Cloud,
  Cpu,
  Database,
  Layers,
  Loader2,
  Lock,
  Shield,
  Terminal,
  X,
  XCircle,
} from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';
import type {
  ConnectionSaveRequest,
  ConnectionTestResult,
  DataSourceCategory,
  DataSourceType,
  EnvironmentTag,
} from '../types/linkhub';

interface EngineCatalogItem {
  type: DataSourceType;
  label: string;
  badge?: string;
  category: DataSourceCategory;
  defaultPort: number;
  defaultUser: string;
  defaultHost: string;
  defaultDb: string;
}

const ENGINE_CATALOG: EngineCatalogItem[] = [
  // Relational (10)
  { type: 'MYSQL', label: 'MySQL', category: 'RDBMS', defaultPort: 3306, defaultUser: 'root', defaultHost: '127.0.0.1', defaultDb: '' },
  { type: 'POSTGRESQL', label: 'PostgreSQL', category: 'RDBMS', defaultPort: 5432, defaultUser: 'postgres', defaultHost: '127.0.0.1', defaultDb: 'postgres' },
  { type: 'SQLITE', label: 'SQLite', category: 'RDBMS', defaultPort: 0, defaultUser: '', defaultHost: '/path/to/database.db', defaultDb: 'main' },
  { type: 'ORACLE', label: 'Oracle', category: 'RDBMS', defaultPort: 1521, defaultUser: 'system', defaultHost: '127.0.0.1', defaultDb: 'ORCL' },
  { type: 'SQLSERVER', label: 'SQL Server', category: 'RDBMS', defaultPort: 1433, defaultUser: 'sa', defaultHost: '127.0.0.1', defaultDb: 'master' },
  { type: 'CLICKHOUSE', label: 'ClickHouse', category: 'RDBMS', defaultPort: 8123, defaultUser: 'default', defaultHost: '127.0.0.1', defaultDb: 'default' },
  { type: 'DAMENG', label: '达梦 DM', badge: '国产', category: 'RDBMS', defaultPort: 5236, defaultUser: 'SYSDBA', defaultHost: '127.0.0.1', defaultDb: 'SYSDBA' },
  { type: 'OCEANBASE', label: 'OceanBase', badge: '国产', category: 'RDBMS', defaultPort: 2881, defaultUser: 'root@sys', defaultHost: '127.0.0.1', defaultDb: '' },
  { type: 'TIDB', label: 'TiDB', badge: '国产', category: 'RDBMS', defaultPort: 4000, defaultUser: 'root', defaultHost: '127.0.0.1', defaultDb: 'test' },
  { type: 'KINGBASE', label: '人大金仓', badge: '国产', category: 'RDBMS', defaultPort: 54321, defaultUser: 'system', defaultHost: '127.0.0.1', defaultDb: 'test' },
  // NoSQL (3)
  { type: 'REDIS', label: 'Redis / Valkey', category: 'NOSQL', defaultPort: 6379, defaultUser: '', defaultHost: '127.0.0.1', defaultDb: '0' },
  { type: 'MONGODB', label: 'MongoDB', category: 'NOSQL', defaultPort: 27017, defaultUser: '', defaultHost: '127.0.0.1', defaultDb: 'admin' },
  { type: 'ELASTICSEARCH', label: 'Elasticsearch', category: 'NOSQL', defaultPort: 9200, defaultUser: 'elastic', defaultHost: '127.0.0.1', defaultDb: '' },
  // Vector (3)
  { type: 'QDRANT', label: 'Qdrant', category: 'VECTOR', defaultPort: 6333, defaultUser: '', defaultHost: '127.0.0.1', defaultDb: '' },
  { type: 'MILVUS', label: 'Milvus', category: 'VECTOR', defaultPort: 19530, defaultUser: 'root', defaultHost: '127.0.0.1', defaultDb: 'default' },
  { type: 'PGVECTOR', label: 'PgVector', category: 'VECTOR', defaultPort: 5432, defaultUser: 'postgres', defaultHost: '127.0.0.1', defaultDb: 'postgres' },
  // Object Storage (2)
  { type: 'ALIYUN_OSS', label: '阿里云 OSS', badge: '云存储', category: 'OBJECT_STORAGE', defaultPort: 443, defaultUser: '', defaultHost: 'oss-cn-hangzhou.aliyuncs.com', defaultDb: '' },
  { type: 'TENCENT_COS', label: '腾讯云 COS', badge: '云存储', category: 'OBJECT_STORAGE', defaultPort: 443, defaultUser: '', defaultHost: 'ap-guangzhou', defaultDb: '' },
  // SSH (1)
  { type: 'SSH', label: 'SSH / SFTP', category: 'SSH', defaultPort: 22, defaultUser: 'root', defaultHost: '127.0.0.1', defaultDb: '' },
];

type CategoryFilter = 'ALL' | DataSourceCategory;

export function ConnectionModal() {
  const {
    connectionModalOpen,
    editingConnection,
    closeConnectionModal,
    connections,
    refreshConnections,
    notify,
  } = useWorkspaceStore();

  const [catFilter, setCatFilter] = useState<CategoryFilter>('ALL');
  const [form, setForm] = useState<ConnectionSaveRequest>({
    name: '',
    groupName: 'Workspace',
    type: 'MYSQL',
    environment: 'DEV',
    host: '127.0.0.1',
    port: 3306,
    databaseName: '',
    username: 'root',
    password: '',
    privateKey: '',
    privateKeyPassphrase: '',
    apiToken: '',
    sslEnabled: false,
    readOnly: false,
    sshTunnelId: '',
    notes: '',
    extraOptions: {},
  });
  const [testing, setTesting] = useState(false);
  const [saving, setSaving] = useState(false);
  const [showAdvanced, setShowAdvanced] = useState(false);
  const [testResult, setTestResult] = useState<ConnectionTestResult | null>(null);

  useEffect(() => {
    if (!connectionModalOpen) return;
    setTestResult(null);
    setCatFilter('ALL');
    setShowAdvanced(Boolean(editingConnection?.sslEnabled && editingConnection.category !== 'OBJECT_STORAGE'));
    if (editingConnection) {
      setForm({
        id: editingConnection.id,
        name: editingConnection.name,
        groupName: editingConnection.groupName,
        type: editingConnection.type,
        environment: editingConnection.environment,
        host: editingConnection.host,
        port: editingConnection.port,
        databaseName: editingConnection.databaseName,
        username: editingConnection.username,
        password: '',
        privateKey: '',
        privateKeyPassphrase: '',
        apiToken: '',
        sslEnabled: editingConnection.sslEnabled,
        readOnly: editingConnection.readOnly,
        sshTunnelId: editingConnection.sshTunnelId || '',
        notes: editingConnection.notes || '',
        extraOptions: editingConnection.extraOptions || {},
      });
    } else {
      setForm({
        name: '',
        groupName: 'Workspace',
        type: 'MYSQL',
        environment: 'DEV',
        host: '127.0.0.1',
        port: 3306,
        databaseName: '',
        username: 'root',
        password: '',
        privateKey: '',
        privateKeyPassphrase: '',
        apiToken: '',
        sslEnabled: false,
        readOnly: false,
        sshTunnelId: '',
        notes: '',
        extraOptions: {},
      });
    }
  }, [connectionModalOpen, editingConnection]);

  if (!connectionModalOpen) return null;

  const sshConnections = connections.filter((c) => c.type === 'SSH' && c.id !== editingConnection?.id);
  const visibleEngines = catFilter === 'ALL' ? ENGINE_CATALOG : ENGINE_CATALOG.filter((e) => e.category === catFilter);

  const selectType = (item: EngineCatalogItem) => {
    setForm((f) => ({
      ...f,
      type: item.type,
      port: item.defaultPort,
      host: item.defaultHost,
      username: item.defaultUser,
      databaseName: item.defaultDb,
      sslEnabled: item.category === 'OBJECT_STORAGE',
      extraOptions: {},
    }));
    setShowAdvanced(false);
    setTestResult(null);
  };

  const handleTest = async () => {
    setTesting(true);
    setTestResult(null);
    try {
      const res = await api.testTransientConnection({
        ...form,
        name: form.name || 'Connection Test',
        sshTunnelId: form.sshTunnelId || null,
      });
      setTestResult(res);
    } catch (e) {
      setTestResult({
        connected: false,
        latencyMs: 0,
        serverVersion: null,
        hostFingerprint: null,
        message: e instanceof Error ? e.message : 'Connection failed',
        metadata: {},
      });
    } finally {
      setTesting(false);
    }
  };

  const handleSave = async () => {
    const engineMeta = ENGINE_CATALOG.find((e) => e.type === form.type);
    const resolvedName =
      form.name.trim() ||
      `${engineMeta?.label || form.type} (${form.databaseName?.trim() || form.host || 'local'})`;
    setSaving(true);
    try {
      await api.saveConnection({
        ...form,
        name: resolvedName,
        sshTunnelId: form.sshTunnelId || null,
      });
      await refreshConnections();
      notify('success', `Saved "${resolvedName}" (credentials encrypted with AES-256-GCM)`);
      closeConnectionModal();
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to save connection');
    } finally {
      setSaving(false);
    }
  };

  const isSqlite = form.type === 'SQLITE';
  const isSsh = form.type === 'SSH';
  const isOss = form.type === 'ALIYUN_OSS';
  const isCos = form.type === 'TENCENT_COS';
  const isObjectStorage = isOss || isCos;
  const isTokenOptional = form.type === 'QDRANT' || form.type === 'MILVUS' || form.type === 'ELASTICSEARCH' || isObjectStorage;

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 backdrop-blur-[3px] p-4">
      <div
        role="dialog"
        aria-modal="true"
        aria-label="Connection Profile"
        className="w-full max-w-[760px] max-h-[90vh] flex flex-col rounded-xl border overflow-hidden animate-fade-in lh-elevated"
        style={{ borderColor: 'var(--border-strong)' }}
      >
        {/* Header */}
        <div className="px-5 py-3.5 border-b flex items-center justify-between" style={{ borderColor: 'var(--border-subtle)' }}>
          <div className="flex items-center gap-2.5">
            <Database size={16} className="text-sky-400" />
            <h2 className="text-[14px] font-semibold">
              {editingConnection ? 'Edit Connection Profile' : 'New Connection (19 Engines Ready)'}
            </h2>
          </div>
          <button onClick={closeConnectionModal} className="lh-btn !px-1.5">
            <X size={15} />
          </button>
        </div>

        {/* Body */}
        <div className="flex-1 overflow-y-auto p-5 space-y-4">
          {/* Category Filter Pills + Engine Grid */}
          <div className="space-y-2.5">
            <div className="flex items-center justify-between gap-2 flex-wrap">
              <label className="text-[11px] font-medium uppercase tracking-wider" style={{ color: 'var(--text-muted)' }}>
                Engine / Protocol
              </label>
              <div className="flex items-center gap-1">
                {(
                  [
                    { id: 'ALL', label: 'All (19)' },
                    { id: 'RDBMS', label: 'RDBMS (10)' },
                    { id: 'NOSQL', label: 'NoSQL (3)' },
                    { id: 'VECTOR', label: 'Vector (3)' },
                    { id: 'OBJECT_STORAGE', label: 'OSS / COS (2)' },
                    { id: 'SSH', label: 'SSH (1)' },
                  ] as const
                ).map((c) => (
                  <button
                    key={c.id}
                    type="button"
                    onClick={() => setCatFilter(c.id)}
                    className={`px-2 py-0.5 rounded text-[11px] font-medium cursor-pointer transition-colors ${
                      catFilter === c.id ? 'bg-sky-500/18 text-sky-300' : 'hover:bg-white/[0.05]'
                    }`}
                    style={catFilter !== c.id ? { color: 'var(--text-muted)' } : undefined}
                  >
                    {c.label}
                  </button>
                ))}
              </div>
            </div>

            <div className="grid grid-cols-5 gap-2">
              {visibleEngines.map((item) => {
                const selected = form.type === item.type;
                return (
                  <button
                    key={item.type}
                    type="button"
                    onClick={() => selectType(item)}
                    className={`p-2 rounded-lg border text-left transition-all cursor-pointer ${
                      selected ? 'border-sky-400 bg-sky-500/12' : 'hover:border-slate-500/40'
                    }`}
                    style={!selected ? { backgroundColor: 'var(--bg-surface)', borderColor: 'var(--border-subtle)' } : undefined}
                  >
                    <div className="flex items-center justify-between mb-1">
                      {item.category === 'SSH' ? (
                        <Terminal size={13} className="text-emerald-400" />
                      ) : item.category === 'VECTOR' ? (
                        <Cpu size={13} className="text-sky-400" />
                      ) : item.category === 'NOSQL' ? (
                        <Layers size={13} className="text-amber-400" />
                      ) : item.category === 'OBJECT_STORAGE' ? (
                        <Cloud size={13} className="text-sky-400" />
                      ) : (
                        <Database size={13} className="text-sky-400" />
                      )}
                      {item.badge && (
                        <span
                          className="text-[9px] font-mono px-1 rounded"
                          style={{ backgroundColor: 'var(--bg-elevated)', color: 'var(--text-muted)' }}
                        >
                          {item.badge}
                        </span>
                      )}
                    </div>
                    <div className="text-[11.5px] font-medium truncate">{item.label}</div>
                  </button>
                );
              })}
            </div>
          </div>

          {/* General Metadata */}
          <div className="grid grid-cols-3 gap-3">
            <div>
              <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                Connection Name
              </label>
              <input
                value={form.name}
                onChange={(e) => setForm({ ...form, name: e.target.value })}
                placeholder={isOss ? 'e.g. Prod Assets OSS' : isCos ? 'e.g. Media CDN COS' : 'e.g. Prod Billing DB'}
                className="lh-input"
              />
            </div>
            <div>
              <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                Group / Folder
              </label>
              <input
                value={form.groupName}
                onChange={(e) => setForm({ ...form, groupName: e.target.value })}
                placeholder="Workspace"
                className="lh-input"
              />
            </div>
            <div>
              <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                Environment Safety Tag
              </label>
              <select
                value={form.environment}
                onChange={(e) => {
                  const env = e.target.value as EnvironmentTag;
                  setForm({ ...form, environment: env, readOnly: env === 'PROD' ? true : form.readOnly });
                }}
                className="lh-input"
              >
                <option value="DEV">DEV (Development)</option>
                <option value="TEST">TEST (QA / Testing)</option>
                <option value="STAGING">STAGING (Pre-Prod)</option>
                <option value="PROD">PROD (Production Guard)</option>
              </select>
            </div>
          </div>

          {/* Endpoint / Host / Port / DB / Bucket */}
          <div className="grid grid-cols-12 gap-3">
            <div className={isSqlite ? 'col-span-12' : isObjectStorage ? 'col-span-7' : 'col-span-6'}>
              <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                {isSqlite
                  ? 'SQLite File Path'
                  : isOss
                  ? 'OSS Endpoint (e.g. oss-cn-hangzhou.aliyuncs.com)'
                  : isCos
                  ? 'COS Region (e.g. ap-guangzhou, ap-shanghai)'
                  : 'Host / IP Address'}
              </label>
              <input
                value={form.host}
                onChange={(e) => setForm({ ...form, host: e.target.value })}
                className="lh-input font-mono"
              />
            </div>

            {!isSqlite && !isObjectStorage && (
              <div className="col-span-2">
                <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                  Port
                </label>
                <input
                  type="number"
                  value={form.port ?? ''}
                  onChange={(e) => setForm({ ...form, port: Number(e.target.value) })}
                  className="lh-input font-mono"
                />
              </div>
            )}

            {!isSqlite && (
              <div className={isObjectStorage ? 'col-span-5' : 'col-span-4'}>
                <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                  {isObjectStorage
                    ? 'Default Bucket (optional)'
                    : isSsh
                    ? 'Default Path (opt.)'
                    : form.type === 'ORACLE'
                    ? 'Service Name / SID'
                    : form.type === 'DAMENG'
                    ? 'Schema (optional)'
                    : form.type === 'REDIS'
                    ? 'DB Index (0-15)'
                    : 'Database'}
                </label>
                <input
                  value={form.databaseName}
                  onChange={(e) => setForm({ ...form, databaseName: e.target.value })}
                  placeholder={isCos ? 'my-bucket-1250000000' : isOss ? 'my-oss-bucket' : ''}
                  className="lh-input font-mono"
                />
              </div>
            )}
          </div>

          {/* Engine-specific mode options (Oracle SID/Service, OceanBase Tenant Mode) */}
          {form.type === 'ORACLE' && (
            <div className="flex items-center gap-3 text-[12px]">
              <span style={{ color: 'var(--text-secondary)' }}>Oracle Mode:</span>
              <select
                value={form.extraOptions?.oracleMode || 'SERVICE'}
                onChange={(e) => setForm({ ...form, extraOptions: { ...form.extraOptions, oracleMode: e.target.value } })}
                className="lh-input !w-[180px]"
              >
                <option value="SERVICE">Service Name (@//host:port/svc)</option>
                <option value="SID">SID (@host:port:sid)</option>
              </select>
            </div>
          )}

          {form.type === 'OCEANBASE' && (
            <div className="flex items-center gap-3 text-[12px]">
              <span style={{ color: 'var(--text-secondary)' }}>OceanBase Tenant Mode:</span>
              <select
                value={form.extraOptions?.tenantMode || 'MYSQL'}
                onChange={(e) => setForm({ ...form, extraOptions: { ...form.extraOptions, tenantMode: e.target.value } })}
                className="lh-input !w-[180px]"
              >
                <option value="MYSQL">MySQL Tenant Mode</option>
                <option value="ORACLE">Oracle Tenant Mode</option>
              </select>
            </div>
          )}

          {/* Auth Credentials (AES-256-GCM Vault) */}
          {!isSqlite && (
            <div className="grid grid-cols-2 gap-3">
              {form.type !== 'QDRANT' && (
                <div>
                  <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                    {isOss ? 'AccessKey ID' : isCos ? 'SecretId' : form.type === 'OCEANBASE' ? 'Username (user@tenant)' : 'Username'}
                  </label>
                  <input
                    value={form.username}
                    onChange={(e) => setForm({ ...form, username: e.target.value })}
                    className="lh-input font-mono"
                  />
                </div>
              )}

              {form.type !== 'QDRANT' && (
                <div>
                  <label className="block text-[11px] mb-1 flex items-center gap-1" style={{ color: 'var(--text-secondary)' }}>
                    <Lock size={11} className="text-emerald-400" />
                    {isOss ? 'AccessKey Secret (Vault)' : isCos ? 'SecretKey (Vault)' : 'Password (AES-256-GCM Vault)'}
                  </label>
                  <input
                    type="password"
                    value={form.password || ''}
                    onChange={(e) => setForm({ ...form, password: e.target.value })}
                    placeholder={editingConnection?.hasPassword ? '•••••••• (leave blank to keep)' : 'Enter secret'}
                    className="lh-input font-mono"
                  />
                </div>
              )}

              {isTokenOptional && (
                <div className="col-span-2">
                  <label className="block text-[11px] mb-1 flex items-center gap-1" style={{ color: 'var(--text-secondary)' }}>
                    <Lock size={11} className="text-emerald-400" />
                    {isObjectStorage
                      ? 'STS Security / Session Token (Optional, AES-256-GCM Vault)'
                      : 'API Key / Bearer Token (Optional, AES-256-GCM Vault)'}
                  </label>
                  <input
                    type="password"
                    value={form.apiToken || ''}
                    onChange={(e) => setForm({ ...form, apiToken: e.target.value })}
                    placeholder="Optional API key or temporary STS token"
                    className="lh-input font-mono"
                  />
                </div>
              )}
            </div>
          )}

          {/* SSH Private Key */}
          {isSsh && (
            <div className="space-y-2">
              <label className="block text-[11px]" style={{ color: 'var(--text-secondary)' }}>
                OpenSSH Private Key (Ed25519 / RSA / ECDSA — Optional)
              </label>
              <textarea
                rows={3}
                value={form.privateKey || ''}
                onChange={(e) => setForm({ ...form, privateKey: e.target.value })}
                placeholder="-----BEGIN OPENSSH PRIVATE KEY-----"
                className="lh-textarea font-mono text-[11px]"
              />
              <input
                type="password"
                value={form.privateKeyPassphrase || ''}
                onChange={(e) => setForm({ ...form, privateKeyPassphrase: e.target.value })}
                placeholder="Private key passphrase (optional)"
                className="lh-input font-mono"
              />
            </div>
          )}

          {/* Protection, SSH Tunnel & Optional Advanced SSL */}
          <div
            className="p-3 rounded-lg border space-y-3"
            style={{ backgroundColor: 'var(--bg-surface)', borderColor: 'var(--border-subtle)' }}
          >
            <div className="flex items-center justify-between gap-4">
              <label className="flex items-center gap-2 cursor-pointer text-[12px]">
                <input
                  type="checkbox"
                  checked={form.readOnly}
                  onChange={(e) => setForm({ ...form, readOnly: e.target.checked })}
                  className="accent-amber-500"
                />
                <span className="flex items-center gap-1">
                  <Shield size={12} className="text-amber-400" />
                  Read-Only Protection Guard
                </span>
              </label>

              {!isSqlite && !isSsh && (
                <button
                  type="button"
                  onClick={() => setShowAdvanced((v) => !v)}
                  className="flex items-center gap-1 text-[11.5px] cursor-pointer hover:underline"
                  style={{ color: 'var(--text-muted)' }}
                >
                  {showAdvanced ? <ChevronDown size={13} /> : <ChevronRight size={13} />}
                  <span>Advanced SSL / TLS</span>
                </button>
              )}
            </div>

            {showAdvanced && !isSqlite && !isSsh && (
              <div
                className="pt-2 border-t flex items-center justify-between gap-3 text-[12px]"
                style={{ borderColor: 'var(--border-subtle)' }}
              >
                <label className="flex items-center gap-2 cursor-pointer">
                  <input
                    type="checkbox"
                    checked={form.sslEnabled}
                    onChange={(e) => setForm({ ...form, sslEnabled: e.target.checked })}
                    className="accent-sky-500"
                  />
                  <span>
                    {isObjectStorage
                      ? 'Use HTTPS Endpoint (Recommended for OSS / COS)'
                      : 'Force SSL / TLS Encryption (Only for cloud DBs requiring TLS)'}
                  </span>
                </label>
              </div>
            )}

            {!isSsh && !isSqlite && !isObjectStorage && (
              <div>
                <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                  SSH Bastion Tunnel (Transparent Encrypted Port Forward)
                </label>
                <select
                  value={form.sshTunnelId || ''}
                  onChange={(e) => setForm({ ...form, sshTunnelId: e.target.value })}
                  className="lh-input"
                >
                  <option value="">Direct Connection (No SSH Tunnel)</option>
                  {sshConnections.map((s) => (
                    <option key={s.id} value={s.id}>
                      Via SSH: {s.name} ({s.username}@{s.host}:{s.port})
                    </option>
                  ))}
                </select>
              </div>
            )}
          </div>

          {/* Test Result Banner */}
          {testResult && (
            <div
              className={`p-3 rounded-lg border text-[12px] flex items-start gap-2.5 ${
                testResult.connected
                  ? 'bg-emerald-500/10 border-emerald-500/30 text-emerald-300'
                  : 'bg-red-500/10 border-red-500/30 text-red-300'
              }`}
            >
              {testResult.connected ? (
                <CheckCircle2 size={16} className="shrink-0 mt-0.5" />
              ) : (
                <XCircle size={16} className="shrink-0 mt-0.5" />
              )}
              <div className="min-w-0">
                <div className="font-medium">{testResult.message}</div>
                {testResult.serverVersion && (
                  <div className="text-[11px] font-mono opacity-85 mt-0.5">
                    Server: {testResult.serverVersion} ({testResult.latencyMs}ms)
                  </div>
                )}
                {testResult.hostFingerprint && (
                  <div className="text-[11px] font-mono opacity-80 mt-0.5 truncate">
                    Host Key: {testResult.hostFingerprint}
                  </div>
                )}
              </div>
            </div>
          )}
        </div>

        {/* Footer */}
        <div
          className="px-5 py-3 border-t flex items-center justify-between"
          style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
        >
          <button onClick={handleTest} disabled={testing} className="lh-btn lh-btn-subtle">
            {testing && <Loader2 size={13} className="animate-spin" />}
            Test Connection
          </button>
          <div className="flex items-center gap-2">
            <button onClick={closeConnectionModal} className="lh-btn">
              Cancel
            </button>
            <button onClick={handleSave} disabled={saving} className="lh-btn lh-btn-primary">
              {saving && <Loader2 size={13} className="animate-spin" />}
              Save to Encrypted Vault
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
