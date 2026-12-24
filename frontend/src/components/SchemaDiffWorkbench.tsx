import { useState } from 'react';
import Editor from '@monaco-editor/react';
import { ArrowRight, Check, Copy, GitCompareArrows, Loader2, Play } from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';
import type { SchemaDiffReport } from '../types/linkhub';

export function SchemaDiffWorkbench() {
  const { connections, theme, openTab, notify } = useWorkspaceStore();
  const rdbmsConns = connections.filter((c) => c.category === 'RDBMS');

  const [sourceConnId, setSourceConnId] = useState(rdbmsConns[0]?.id || '');
  const [sourceDb, setSourceDb] = useState(rdbmsConns[0]?.databaseName || 'main');
  const [targetConnId, setTargetConnId] = useState(rdbmsConns[1]?.id || rdbmsConns[0]?.id || '');
  const [targetDb, setTargetDb] = useState(rdbmsConns[1]?.databaseName || rdbmsConns[0]?.databaseName || 'main');

  const [running, setRunning] = useState(false);
  const [report, setReport] = useState<SchemaDiffReport | null>(null);
  const [copied, setCopied] = useState(false);

  const runDiff = async () => {
    if (!sourceConnId || !targetConnId) {
      notify('error', 'Select both source and target connections');
      return;
    }
    setRunning(true);
    try {
      const res = await api.compareSchemas({
        sourceConnectionId: sourceConnId,
        sourceDatabase: sourceDb,
        targetConnectionId: targetConnId,
        targetDatabase: targetDb,
      });
      setReport(res);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Schema comparison failed');
    } finally {
      setRunning(false);
    }
  };

  const openMigrationInTarget = () => {
    if (!report || !targetConnId) return;
    openTab({
      kind: 'sql',
      title: `Migration → ${report.targetLabel}`,
      connectionId: targetConnId,
      database: targetDb,
      sql: report.migrationSql,
    });
  };

  return (
    <div className="flex flex-col h-full min-h-0" style={{ backgroundColor: 'var(--bg-surface)' }}>
      {/* Dual Comparison Selector Bar */}
      <div
        className="px-4 py-2.5 border-b flex flex-wrap items-center justify-between gap-3"
        style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
      >
        <div className="flex items-center gap-2 flex-wrap">
          <GitCompareArrows size={15} className="text-sky-400 shrink-0" />
          <select
            value={sourceConnId}
            onChange={(e) => {
              const id = e.target.value;
              setSourceConnId(id);
              const found = rdbmsConns.find((c) => c.id === id);
              if (found) setSourceDb(found.databaseName || 'main');
            }}
            className="lh-input !h-[28px] !w-[220px]"
          >
            {rdbmsConns.map((c) => (
              <option key={c.id} value={c.id}>
                Source: {c.name} ({c.environment})
              </option>
            ))}
          </select>
          <input
            value={sourceDb}
            onChange={(e) => setSourceDb(e.target.value)}
            placeholder="Source DB"
            className="lh-input !h-[28px] !w-[105px] font-mono"
          />

          <ArrowRight size={14} style={{ color: 'var(--text-muted)' }} />

          <select
            value={targetConnId}
            onChange={(e) => {
              const id = e.target.value;
              setTargetConnId(id);
              const found = rdbmsConns.find((c) => c.id === id);
              if (found) setTargetDb(found.databaseName || 'main');
            }}
            className="lh-input !h-[28px] !w-[220px]"
          >
            {rdbmsConns.map((c) => (
              <option key={c.id} value={c.id}>
                Target: {c.name} ({c.environment})
              </option>
            ))}
          </select>
          <input
            value={targetDb}
            onChange={(e) => setTargetDb(e.target.value)}
            placeholder="Target DB"
            className="lh-input !h-[28px] !w-[105px] font-mono"
          />
        </div>

        <button id="btn-run-schema-diff" onClick={runDiff} disabled={running} className="lh-btn lh-btn-primary !h-[28px]">
          {running ? <Loader2 size={13} className="animate-spin" /> : <Play size={12} />}
          Compare Schemas
        </button>
      </div>

      {/* Results Split */}
      {!report ? (
        <div className="flex-1 flex flex-col items-center justify-center p-8 text-center gap-2" style={{ color: 'var(--text-muted)' }}>
          <GitCompareArrows size={28} className="opacity-35" />
          <div className="text-[13px] font-medium" style={{ color: 'var(--text-primary)' }}>
            Cross-Database Schema Diff & Migration Planner
          </div>
          <p className="text-[12px] max-w-[420px]">
            Select any Source and Target relational databases (e.g. DEV vs PROD) to compute table, column, and index differences with ready-to-review migration SQL.
          </p>
        </div>
      ) : (
        <div className="flex-1 min-h-0 flex flex-col">
          {/* Summary Bar */}
          <div
            className="px-4 py-2 border-b flex items-center justify-between text-[11.5px] font-mono"
            style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
          >
            <div className="flex items-center gap-3">
              <span className="px-2 py-0.5 rounded bg-emerald-500/15 text-emerald-400">
                +{report.summary.addedTables} Added
              </span>
              <span className="px-2 py-0.5 rounded bg-amber-500/15 text-amber-400">
                ~{report.summary.modifiedTables} Modified
              </span>
              <span className="px-2 py-0.5 rounded bg-red-500/15 text-red-400">
                -{report.summary.removedTables} Removed
              </span>
              <span className="px-2 py-0.5 rounded bg-slate-500/15" style={{ color: 'var(--text-secondary)' }}>
                ={report.summary.identicalTables} Identical
              </span>
            </div>
            <div className="flex items-center gap-2">
              <button
                onClick={async () => {
                  await navigator.clipboard.writeText(report.migrationSql);
                  setCopied(true);
                  setTimeout(() => setCopied(false), 1400);
                }}
                className="lh-btn lh-btn-subtle !h-[24px]"
              >
                {copied ? <Check size={12} className="text-emerald-400" /> : <Copy size={12} />}
                Copy SQL
              </button>
              <button onClick={openMigrationInTarget} className="lh-btn lh-btn-primary !h-[24px]">
                Open in Target SQL IDE
              </button>
            </div>
          </div>

          <div className="flex-1 min-h-0 flex">
            {/* Left: Table Diff Explorer */}
            <div className="w-[45%] border-r overflow-y-auto p-3 space-y-2" style={{ borderColor: 'var(--border-subtle)' }}>
              {report.tableDiffs.map((td) => (
                <div
                  key={td.tableName}
                  className="p-3 rounded-lg border space-y-2"
                  style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
                >
                  <div className="flex items-center justify-between font-mono text-[12px]">
                    <span className="font-semibold">{td.tableName}</span>
                    <span
                      className={`text-[10px] px-1.5 py-0.5 rounded font-semibold ${
                        td.status === 'ADDED'
                          ? 'bg-emerald-500/15 text-emerald-400'
                          : td.status === 'REMOVED'
                          ? 'bg-red-500/15 text-red-400'
                          : td.status === 'MODIFIED'
                          ? 'bg-amber-500/15 text-amber-400'
                          : 'bg-slate-500/15 text-slate-400'
                      }`}
                    >
                      {td.status}
                    </span>
                  </div>

                  {td.columnDiffs.length > 0 && (
                    <div className="space-y-1 pt-1 border-t font-mono text-[11px]" style={{ borderColor: 'var(--border-subtle)' }}>
                      {td.columnDiffs.map((cd) => (
                        <div key={cd.columnName} className="flex items-center justify-between gap-2">
                          <span
                            className={
                              cd.status === 'ADDED'
                                ? 'text-emerald-400'
                                : cd.status === 'REMOVED'
                                ? 'text-red-400'
                                : 'text-amber-400'
                            }
                          >
                            {cd.status === 'ADDED' ? '+' : cd.status === 'REMOVED' ? '-' : '~'} {cd.columnName}
                          </span>
                          <span className="truncate" style={{ color: 'var(--text-muted)' }}>
                            {cd.targetSpec ? `${cd.targetSpec} → ` : ''}
                            {cd.sourceSpec || 'DROP'}
                          </span>
                        </div>
                      ))}
                    </div>
                  )}

                  {td.indexChanges.length > 0 && (
                    <div className="text-[11px] font-mono text-sky-400 space-y-0.5">
                      {td.indexChanges.map((idx, i) => (
                        <div key={i}>{idx}</div>
                      ))}
                    </div>
                  )}
                </div>
              ))}
            </div>

            {/* Right: Generated Migration SQL */}
            <div className="flex-1 min-w-0 flex flex-col">
              <div
                className="px-3 py-1.5 border-b text-[11px] font-mono uppercase"
                style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)', color: 'var(--text-muted)' }}
              >
                Generated Migration Script (Review Before Executing)
              </div>
              <div className="flex-1 min-h-0">
                <Editor
                  height="100%"
                  defaultLanguage="sql"
                  theme={theme === 'dark' ? 'vs-dark' : 'vs'}
                  value={report.migrationSql}
                  options={{
                    readOnly: true,
                    fontFamily: "'JetBrains Mono', monospace",
                    fontSize: 12.5,
                    minimap: { enabled: false },
                    padding: { top: 12 },
                  }}
                />
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
