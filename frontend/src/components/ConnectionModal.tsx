import { useEffect, useState } from 'react';
import {
  CheckCircle2,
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

const TYPE_CATALOG: {
  type: DataSourceType;
  label: string;
  category: DataSourceCategory;
  defaultPort: number;
  ready: boolean;
}[] = [
  { type: 'MYSQL', label: 'MySQL', category: 'RDBMS', defaultPort: 3306, ready: true },
  { type: 'POSTGRESQL', label: 'PostgreSQL', category: 'RDBMS', defaultPort: 5432, ready: true },
  { type: 'SQLITE', label: 'SQLite', category: 'RDBMS', defaultPort: 0, ready: true },
  { type: 'REDIS', label: 'Redis / Valkey', category: 'NOSQL', defaultPort: 6379, ready: true },
  { type: 'QDRANT', label: 'Qdrant Vector', category: 'VECTOR', defaultPort: 6333, ready: true },
  { type: 'SSH', label: 'SSH / SFTP', category: 'SSH', defaultPort: 22, ready: true },
  { type: 'ORACLE', label: 'Oracle', category: 'RDBMS', defaultPort: 1521, ready: false },
  { type: 'CLICKHOUSE', label: 'ClickHouse', category: 'RDBMS', defaultPort: 8123, ready: false },
  { type: 'MONGODB', label: 'MongoDB', category: 'NOSQL', defaultPort: 27017, ready: false },
  { type: 'MILVUS', label: 'Milvus', category: 'VECTOR', defaultPort: 19530, ready: false },
];

export function ConnectionModal() {
  const {
    connectionModalOpen,
    editingConnection,
    closeConnectionModal,
    connections,
    refreshConnections,
    notify,
  } = useWorkspaceStore();

  const [form, setForm] = useState<ConnectionSaveRequest>({
    name: '',
    groupName: 'Default',
    type: 'POSTGRESQL',
    environment: 'DEV',
    host: '127.0.0.1',
    port: 5432,
    databaseName: '',
    username: '',
    password: '',
    privateKey: '',
    privateKeyPassphrase: '',
    apiToken: '',
    sslEnabled: false,
    readOnly: false,
    sshTunnelId: '',
    notes: '',
  });
  const [testing, setTesting] = useState(false);
  const [saving, setSaving] = useState(false);
  const [testResult, setTestResult] = useState<ConnectionTestResult | null>(null);

  useEffect(() => {
    if (!connectionModalOpen) return;
    setTestResult(null);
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
      });
    }
  }, [connectionModalOpen, editingConnection]);

  if (!connectionModalOpen) return null;

  const sshConnections = connections.filter((c) => c.type === 'SSH' && c.id !== editingConnection?.id);

  const selectType = (item: (typeof TYPE_CATALOG)[number]) => {
    setForm((f) => ({
      ...f,
      type: item.type,
      port: item.defaultPort,
      host: item.type === 'SQLITE' ? '/path/to/database.db' : f.host || '127.0.0.1',
      username: item.type === 'POSTGRESQL' ? 'postgres' : item.type === 'SSH' ? 'root' : item.type === 'MYSQL' ? 'root' : '',
    }));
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
    if (!form.name.trim()) {
      notify('error', 'Please enter a connection name');
      return;
    }
    setSaving(true);
    try {
      await api.saveConnection({
        ...form,
        sshTunnelId: form.sshTunnelId || null,
      });
      await refreshConnections();
      notify('success', `Saved "${form.name}" (credentials encrypted with AES-256-GCM)`);
      closeConnectionModal();
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to save connection');
    } finally {
      setSaving(false);
    }
  };

  const isSqlite = form.type === 'SQLITE';
  const isSsh = form.type === 'SSH';
  const isVector = form.type === 'QDRANT' || form.type === 'MILVUS';

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 backdrop-blur-[3px] p-4">
      <div
        role="dialog"
        aria-modal="true"
        aria-label="Connection Profile"
        className="w-full max-w-[680px] max-h-[88vh] flex flex-col rounded-xl border overflow-hidden animate-fade-in lh-elevated"
        style={{ borderColor: 'var(--border-strong)' }}
      >
        {/* Header */}
        <div
          className="px-5 py-3.5 border-b flex items-center justify-between"
          style={{ borderColor: 'var(--border-subtle)' }}
        >
          <div className="flex items-center gap-2.5">
            <Database size={16} className="text-sky-400" />
            <h2 className="text-[14px] font-semibold">
              {editingConnection ? 'Edit Connection Profile' : 'New Connection'}
            </h2>
          </div>
          <button onClick={closeConnectionModal} className="lh-btn !px-1.5">
            <X size={15} />
          </button>
        </div>

        {/* Body */}
        <div className="flex-1 overflow-y-auto p-5 space-y-4">
          {/* Engine Type Grid */}
          <div>
            <label className="block text-[11px] font-medium uppercase tracking-wider mb-2" style={{ color: 'var(--text-muted)' }}>
              Engine / Protocol
            </label>
            <div className="grid grid-cols-5 gap-2">
              {TYPE_CATALOG.map((item) => {
                const selected = form.type === item.type;
                return (
                  <button
                    key={item.type}
                    type="button"
                    disabled={!item.ready}
                    onClick={() => selectType(item)}
                    className={`p-2 rounded-lg border text-left transition-all cursor-pointer ${
                      selected
                        ? 'border-sky-400 bg-sky-500/12'
                        : 'hover:border-slate-500/40'
                    } ${!item.ready ? 'opacity-40 cursor-not-allowed' : ''}`}
                    style={!selected ? { backgroundColor: 'var(--bg-surface)', borderColor: 'var(--border-subtle)' } : undefined}
                  >
                    <div className="flex items-center justify-between mb-1">
                      {item.category === 'SSH' ? (
                        <Terminal size={13} className="text-emerald-400" />
                      ) : item.category === 'VECTOR' ? (
                        <Cpu size={13} className="text-sky-400" />
                      ) : item.category === 'NOSQL' ? (
                        <Layers size={13} className="text-amber-400" />
                      ) : (
                        <Database size={13} className="text-sky-400" />
                      )}
                      {!item.ready && <span className="text-[9px] font-mono">P2</span>}
                    </div>
                    <div className="text-[11.5px] font-medium truncate">{item.label}</div>
                  </button>
                );
              })}
            </div>
          </div>

          {/* General Metadata */}
          <div className="grid grid-cols-3 gap-3">
            <div className="col-span-1">
              <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                Connection Name
              </label>
              <input
                value={form.name}
                onChange={(e) => setForm({ ...form, name: e.target.value })}
                placeholder="e.g. Prod Billing DB"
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
                placeholder="Default"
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

          {/* Host / Port / DB */}
          <div className="grid grid-cols-12 gap-3">
            <div className={isSqlite ? 'col-span-12' : 'col-span-6'}>
              <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                {isSqlite ? 'SQLite File Path' : 'Host / IP Address'}
              </label>
              <input
                value={form.host}
                onChange={(e) => setForm({ ...form, host: e.target.value })}
                placeholder={isSqlite ? '/home/user/data.db' : '127.0.0.1'}
                className="lh-input font-mono"
              />
            </div>
            {!isSqlite && (
              <>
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
                <div className="col-span-4">
                  <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                    {isSsh ? 'Default Path (opt.)' : form.type === 'REDIS' ? 'DB Index (0-15)' : 'Database'}
                  </label>
                  <input
                    value={form.databaseName}
                    onChange={(e) => setForm({ ...form, databaseName: e.target.value })}
                    placeholder={form.type === 'REDIS' ? '0' : 'postgres'}
                    className="lh-input font-mono"
                  />
                </div>
              </>
            )}
          </div>

          {/* Auth Credentials (Vault Protected) */}
          {!isSqlite && (
            <div className="grid grid-cols-2 gap-3">
              {!isVector && (
                <div>
                  <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                    Username
                  </label>
                  <input
                    value={form.username}
                    onChange={(e) => setForm({ ...form, username: e.target.value })}
                    className="lh-input font-mono"
                  />
                </div>
              )}
              <div className={isVector ? 'col-span-2' : ''}>
                <label className="block text-[11px] mb-1 flex items-center gap-1" style={{ color: 'var(--text-secondary)' }}>
                  <Lock size={11} className="text-emerald-400" />
                  {isVector ? 'API Key (AES-256-GCM Vault)' : 'Password (AES-256-GCM Vault)'}
                </label>
                <input
                  type="password"
                  value={isVector ? form.apiToken || '' : form.password || ''}
                  onChange={(e) =>
                    setForm(isVector ? { ...form, apiToken: e.target.value } : { ...form, password: e.target.value })
                  }
                  placeholder={editingConnection?.hasPassword ? '•••••••• (leave blank to keep stored)' : 'Enter secret'}
                  className="lh-input font-mono"
                />
              </div>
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

          {/* Security & SSH Tunneling */}
          <div
            className="p-3 rounded-lg border space-y-3"
            style={{ backgroundColor: 'var(--bg-surface)', borderColor: 'var(--border-subtle)' }}
          >
            <div className="flex items-center justify-between gap-4">
              <label className="flex items-center gap-2 cursor-pointer text-[12px]">
                <input
                  type="checkbox"
                  checked={form.sslEnabled}
                  onChange={(e) => setForm({ ...form, sslEnabled: e.target.checked })}
                  className="accent-sky-500"
                />
                <span>Require TLS / SSL Encryption</span>
              </label>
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
            </div>

            {!isSsh && !isSqlite && (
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
