import { useEffect, useState } from 'react';
import { CheckCircle2, Download, Loader2, Shield, Upload, X } from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';
import type { DataImportResult } from '../types/linkhub';

export function DataTransferModal() {
  const {
    dataTransferModal,
    closeDataTransferModal,
    connections,
    tablesByConnDb,
    loadTablesForDb,
    maskSensitiveData,
    refreshAudit,
    notify,
  } = useWorkspaceStore();

  const rdbmsConns = connections.filter((c) => c.category === 'RDBMS');
  const [mode, setMode] = useState<'export' | 'import'>('export');
  const [connectionId, setConnectionId] = useState('');
  const [database, setDatabase] = useState('main');
  const [tableName, setTableName] = useState('');
  const [exportFormat, setExportFormat] = useState<'csv' | 'json' | 'sql'>('csv');
  const [importFormat, setImportFormat] = useState<'csv' | 'json'>('csv');
  const [maxRows, setMaxRows] = useState(50000);
  const [maskExport, setMaskExport] = useState(maskSensitiveData);
  const [file, setFile] = useState<File | null>(null);
  const [busy, setBusy] = useState(false);
  const [importResult, setImportResult] = useState<DataImportResult | null>(null);

  useEffect(() => {
    if (!dataTransferModal.open) return;
    setImportResult(null);
    setFile(null);
    setMaskExport(maskSensitiveData);
    const connId = dataTransferModal.connectionId || rdbmsConns[0]?.id || '';
    const conn = rdbmsConns.find((c) => c.id === connId);
    const db = dataTransferModal.database || conn?.databaseName || 'main';
    setConnectionId(connId);
    setDatabase(db);
    setTableName(dataTransferModal.tableName || '');
    if (connId) {
      loadTablesForDb(connId, db);
    }
  }, [dataTransferModal.open]);

  if (!dataTransferModal.open) return null;

  const tables = tablesByConnDb[`${connectionId}::${database}`] || [];

  const handleExport = async () => {
    if (!connectionId || !tableName) {
      notify('error', 'Select a connection and table to export');
      return;
    }
    setBusy(true);
    try {
      await api.exportTableFile({
        connectionId,
        database,
        tableName,
        format: exportFormat,
        maxRows,
        maskSensitiveData: maskExport,
      });
      refreshAudit();
      notify('success', `Exported ${tableName}.${exportFormat}`);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Export failed');
    } finally {
      setBusy(false);
    }
  };

  const handleImport = async () => {
    if (!connectionId || !tableName || !file) {
      notify('error', 'Select target table and a CSV/JSON file');
      return;
    }
    setBusy(true);
    setImportResult(null);
    try {
      const res = await api.importTableFile({
        connectionId,
        database,
        tableName,
        format: importFormat,
        file,
      });
      setImportResult(res);
      refreshAudit();
      notify('success', `Imported ${res.insertedRows} rows into ${res.tableName} (${res.durationMs}ms)`);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Transactional batch import failed');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 backdrop-blur-[3px] p-4">
      <div
        role="dialog"
        aria-modal="true"
        aria-label="Batch Data Import and Export"
        className="w-full max-w-[540px] rounded-xl border overflow-hidden lh-elevated animate-fade-in"
        style={{ borderColor: 'var(--border-strong)' }}
      >
        <div className="px-5 py-3.5 border-b flex items-center justify-between" style={{ borderColor: 'var(--border-subtle)' }}>
          <h2 className="text-[14px] font-semibold">Batch Data Transfer (Streaming Engine)</h2>
          <button onClick={closeDataTransferModal} className="lh-btn !px-1.5">
            <X size={15} />
          </button>
        </div>

        {/* Mode Switch */}
        <div className="px-5 pt-3 flex gap-2 border-b" style={{ borderColor: 'var(--border-subtle)' }}>
          <button
            onClick={() => setMode('export')}
            className={`pb-2.5 px-2 text-[12.5px] font-medium border-b-2 flex items-center gap-1.5 cursor-pointer ${
              mode === 'export' ? 'border-sky-400 text-sky-400' : 'border-transparent'
            }`}
            style={mode !== 'export' ? { color: 'var(--text-muted)' } : undefined}
          >
            <Download size={13} />
            Streaming Export
          </button>
          <button
            onClick={() => setMode('import')}
            className={`pb-2.5 px-2 text-[12.5px] font-medium border-b-2 flex items-center gap-1.5 cursor-pointer ${
              mode === 'import' ? 'border-sky-400 text-sky-400' : 'border-transparent'
            }`}
            style={mode !== 'import' ? { color: 'var(--text-muted)' } : undefined}
          >
            <Upload size={13} />
            Transactional Batch Import
          </button>
        </div>

        <div className="p-5 space-y-3.5">
          <div className="grid grid-cols-2 gap-3">
            <div>
              <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                Connection
              </label>
              <select
                value={connectionId}
                onChange={(e) => {
                  const id = e.target.value;
                  setConnectionId(id);
                  const found = rdbmsConns.find((c) => c.id === id);
                  const db = found?.databaseName || 'main';
                  setDatabase(db);
                  if (id) loadTablesForDb(id, db);
                }}
                className="lh-input"
              >
                {rdbmsConns.map((c) => (
                  <option key={c.id} value={c.id}>
                    {c.name} ({c.environment})
                  </option>
                ))}
              </select>
            </div>
            <div>
              <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                Target Table
              </label>
              <select
                value={tableName}
                onChange={(e) => setTableName(e.target.value)}
                className="lh-input font-mono"
              >
                <option value="">Select table...</option>
                {tables.map((t) => (
                  <option key={t.name} value={t.name}>
                    {t.name}
                  </option>
                ))}
              </select>
            </div>
          </div>

          {mode === 'export' ? (
            <>
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                    Export Format
                  </label>
                  <select
                    value={exportFormat}
                    onChange={(e) => setExportFormat(e.target.value as 'csv' | 'json' | 'sql')}
                    className="lh-input"
                  >
                    <option value="csv">CSV (UTF-8 Spreadsheet)</option>
                    <option value="json">JSON (Formatted Array)</option>
                    <option value="sql">SQL Dump (INSERT Statements)</option>
                  </select>
                </div>
                <div>
                  <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                    Row Cap
                  </label>
                  <input
                    type="number"
                    min={1}
                    max={100000}
                    value={maxRows}
                    onChange={(e) => setMaxRows(Number(e.target.value))}
                    className="lh-input font-mono"
                  />
                </div>
              </div>

              <label className="flex items-center gap-2 text-[12px] cursor-pointer">
                <input
                  type="checkbox"
                  checked={maskExport}
                  onChange={(e) => setMaskExport(e.target.checked)}
                  className="accent-sky-500"
                />
                <Shield size={13} className="text-sky-400" />
                <span>Apply PII Privacy Masking to exported file</span>
              </label>
            </>
          ) : (
            <>
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                    Source Format
                  </label>
                  <select
                    value={importFormat}
                    onChange={(e) => setImportFormat(e.target.value as 'csv' | 'json')}
                    className="lh-input"
                  >
                    <option value="csv">CSV (Header row maps to columns)</option>
                    <option value="json">JSON Array of Objects</option>
                  </select>
                </div>
                <div>
                  <label className="block text-[11px] mb-1" style={{ color: 'var(--text-secondary)' }}>
                    Choose File
                  </label>
                  <input
                    type="file"
                    accept=".csv,.json"
                    onChange={(e) => {
                      const f = e.target.files?.[0] || null;
                      setFile(f);
                      if (f?.name.endsWith('.json')) setImportFormat('json');
                      if (f?.name.endsWith('.csv')) setImportFormat('csv');
                    }}
                    className="lh-input !pt-1.5 text-[11.5px]"
                  />
                </div>
              </div>

              <p className="text-[11.5px]" style={{ color: 'var(--text-muted)' }}>
                Runs parameterized JDBC <code className="font-mono">executeBatch()</code> in 500-row chunks inside a single ACID transaction (rolls back cleanly on any constraint error).
              </p>

              {importResult && (
                <div className="p-3 rounded-lg bg-emerald-500/10 border border-emerald-500/30 text-emerald-300 text-[12px] flex items-center gap-2">
                  <CheckCircle2 size={15} />
                  <span>
                    Inserted <strong>{importResult.insertedRows}</strong> rows into{' '}
                    <code className="font-mono">{importResult.tableName}</code> in {importResult.durationMs}ms.
                  </span>
                </div>
              )}
            </>
          )}
        </div>

        <div
          className="px-5 py-3 border-t flex items-center justify-end gap-2"
          style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
        >
          <button onClick={closeDataTransferModal} className="lh-btn">
            Close
          </button>
          {mode === 'export' ? (
            <button onClick={handleExport} disabled={busy} className="lh-btn lh-btn-primary">
              {busy ? <Loader2 size={13} className="animate-spin" /> : <Download size={13} />}
              Export File
            </button>
          ) : (
            <button onClick={handleImport} disabled={busy || !file} className="lh-btn lh-btn-primary">
              {busy ? <Loader2 size={13} className="animate-spin" /> : <Upload size={13} />}
              Run Transactional Import
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
