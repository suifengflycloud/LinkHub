import { useEffect, useRef, useState } from 'react';
import Editor, { type OnMount } from '@monaco-editor/react';
import { format as formatSql } from 'sql-formatter';
import {
  AlertTriangle,
  Cpu,
  Loader2,
  Lock,
  Play,
  Save,
  ShieldAlert,
  Sparkles,
  Square,
  Terminal,
} from 'lucide-react';
import { ApiError, api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';
import type { ExplainPlanTree, QueryResult, SqlSafetyReport, WorkspaceTab } from '../types/linkhub';
import { ExplainPlanVisualizer } from './ExplainPlanVisualizer';
import { VirtualDataGrid } from './VirtualDataGrid';

export function SqlWorkbench({ tab }: { tab: WorkspaceTab }) {
  const {
    theme,
    connections,
    maskSensitiveData,
    updateTabSql,
    refreshScripts,
    refreshHistory,
    refreshAudit,
    notify,
  } = useWorkspaceStore();

  const conn = connections.find((c) => c.id === tab.connectionId);
  const [sql, setSql] = useState(tab.sql || '');
  const [maxRows, setMaxRows] = useState(1000);
  const [running, setRunning] = useState(false);
  const [activeExecId, setActiveExecId] = useState<string | null>(null);
  const [result, setResult] = useState<QueryResult | null>(null);
  const [explainTree, setExplainTree] = useState<ExplainPlanTree | null>(null);
  const [pkColumns, setPkColumns] = useState<string[]>([]);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [bottomTab, setBottomTab] = useState<'results' | 'explain' | 'messages'>('results');
  const [editorHeightPct, setEditorHeightPct] = useState(44);
  const [pendingGuard, setPendingGuard] = useState<{ report: SqlSafetyReport; sqlToRun: string } | null>(null);

  const editorRef = useRef<Parameters<OnMount>[0] | null>(null);
  const containerRef = useRef<HTMLDivElement>(null);
  const runQueryRef = useRef<(overrideSql?: string, confirmedHighRisk?: boolean) => Promise<void>>(async () => {});

  useEffect(() => {
    setSql(tab.sql || '');
    setResult(null);
    setExplainTree(null);
    setErrorMsg(null);
    setPendingGuard(null);
  }, [tab.id]);

  // Load primary keys for inline editing & auto-run table preview tabs
  useEffect(() => {
    if (tab.tableName) {
      api
        .getTableDetails(tab.connectionId, tab.tableName, tab.database, tab.schema)
        .then((details) => {
          setPkColumns(details.columns.filter((c) => c.primaryKey).map((c) => c.name));
        })
        .catch(() => setPkColumns([]));
    } else {
      setPkColumns([]);
    }
    if (tab.tableName && tab.sql && !result && !running) {
      runQuery(tab.sql, false);
    }
  }, [tab.id]);

  const getActiveSql = (): string => {
    const ed = editorRef.current;
    if (ed) {
      const sel = ed.getSelection();
      const model = ed.getModel();
      if (sel && model && !sel.isEmpty()) {
        return model.getValueInRange(sel);
      }
      if (model) {
        return model.getValue();
      }
    }
    return sql;
  };

  const runQuery = async (overrideSql?: string, confirmedHighRisk = false) => {
    const queryText = (overrideSql ?? getActiveSql()).trim();
    if (!queryText) return;
    const execId = `exec-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
    setRunning(true);
    setActiveExecId(execId);
    setErrorMsg(null);
    setBottomTab('results');

    try {
      const res = await api.executeQuery({
        connectionId: tab.connectionId,
        database: tab.database,
        schema: tab.schema,
        sql: queryText,
        maxRows,
        maskSensitiveData,
        confirmedHighRisk,
        executionId: execId,
      });
      setResult(res);
      setPendingGuard(null);
      refreshHistory();
      refreshAudit();
    } catch (e) {
      if (e instanceof ApiError && e.code === 'HIGH_RISK_CONFIRMATION_REQUIRED' && e.data) {
        setPendingGuard({ report: e.data as SqlSafetyReport, sqlToRun: queryText });
      } else {
        setErrorMsg(e instanceof Error ? e.message : 'Query execution failed');
        setBottomTab('messages');
        refreshAudit();
      }
    } finally {
      setRunning(false);
      setActiveExecId(null);
    }
  };

  const handleExplain = async () => {
    const queryText = getActiveSql().trim();
    if (!queryText) return;
    setRunning(true);
    setErrorMsg(null);
    try {
      const tree = await api.getExplainTree({
        connectionId: tab.connectionId,
        database: tab.database,
        schema: tab.schema,
        sql: queryText,
      });
      setExplainTree(tree);
      setBottomTab('explain');
    } catch (e) {
      setErrorMsg(e instanceof Error ? e.message : 'EXPLAIN failed');
      setBottomTab('messages');
    } finally {
      setRunning(false);
    }
  };

  const handleCellEdit = async (rowIndex: number, colIndex: number, newValue: string) => {
    if (!result || !tab.tableName || pkColumns.length === 0) return;
    const targetCol = result.columns[colIndex];
    const row = result.rows[rowIndex];
    if (!targetCol || !row) return;

    const pkMap: Record<string, unknown> = {};
    for (const pk of pkColumns) {
      const idx = result.columns.findIndex((c) => c.name.toLowerCase() === pk.toLowerCase());
      if (idx === -1) {
        notify('error', `Primary key column "${pk}" must be in result set to edit inline`);
        return;
      }
      pkMap[pk] = row[idx];
    }

    try {
      const parsedVal: unknown = newValue === '' || newValue.toUpperCase() === 'NULL' ? null : newValue;
      await api.updateCell(tab.connectionId, {
        database: tab.database,
        schema: tab.schema,
        tableName: tab.tableName,
        columnName: targetCol.name,
        newValue: parsedVal,
        primaryKeyValues: pkMap,
      });
      const updatedRows = result.rows.map((r, rIdx) =>
        rIdx === rowIndex ? r.map((cell, cIdx) => (cIdx === colIndex ? (parsedVal as string | null) : cell)) : r
      );
      setResult({ ...result, rows: updatedRows });
      refreshAudit();
      notify('success', `Committed inline update on ${tab.tableName}.${targetCol.name}`);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Inline cell update failed');
    }
  };

  const handleCancel = async () => {
    if (!activeExecId) return;
    await api.cancelQuery(tab.connectionId, activeExecId);
    notify('info', 'Cancellation signal sent to database engine');
  };

  const handleFormat = () => {
    try {
      const formatted = formatSql(sql, {
        language: conn?.type === 'POSTGRESQL' ? 'postgresql' : conn?.type === 'MYSQL' ? 'mysql' : 'sqlite',
        keywordCase: 'upper',
      });
      setSql(formatted);
      updateTabSql(tab.id, formatted);
    } catch {
      notify('error', 'Could not format SQL dialect');
    }
  };

  const handleSaveScript = async () => {
    const title = window.prompt('Save SQL script as:', tab.title || 'Untitled Query');
    if (!title) return;
    await api.saveScript({
      id: tab.scriptId,
      title,
      folder: 'Workspace',
      connectionId: tab.connectionId,
      dialect: 'sql',
      content: sql,
    });
    await refreshScripts();
    notify('success', `Saved script "${title}" to local SQLite library`);
  };

  runQueryRef.current = runQuery;

  const handleEditorMount: OnMount = (editor, monaco) => {
    editorRef.current = editor;
    monaco.editor.defineTheme('linkhub-obsidian', {
      base: 'vs-dark',
      inherit: true,
      rules: [
        { token: 'keyword', foreground: '38BDF8', fontStyle: 'bold' },
        { token: 'string', foreground: '34D399' },
        { token: 'number', foreground: 'FBBF24' },
        { token: 'comment', foreground: '64748B', fontStyle: 'italic' },
      ],
      colors: {
        'editor.background': '#0E1218',
        'editor.foreground': '#E2E8F0',
        'editorLineNumber.foreground': '#475569',
        'editorLineNumber.activeForeground': '#94A3B8',
        'editor.selectionBackground': '#0284C744',
        'editor.lineHighlightBackground': '#161C26',
        'editorCursor.foreground': '#38BDF8',
      },
    });
    monaco.editor.setTheme(theme === 'dark' ? 'linkhub-obsidian' : 'vs');

    editor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.Enter, () => {
      runQueryRef.current();
    });
  };

  const startSplitResize = (e: React.MouseEvent) => {
    e.preventDefault();
    const rect = containerRef.current?.getBoundingClientRect();
    if (!rect) return;
    const onMove = (mv: MouseEvent) => {
      const pct = ((mv.clientY - rect.top) / rect.height) * 100;
      setEditorHeightPct(Math.max(20, Math.min(78, pct)));
    };
    const onUp = () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  };

  const canInlineEdit = Boolean(tab.tableName && pkColumns.length > 0 && conn && !conn.readOnly && !result?.masked);

  return (
    <div ref={containerRef} className="flex flex-col h-full min-h-0 relative">
      {/* PROD Environment Guardrail Banner */}
      {conn?.environment === 'PROD' && (
        <div className="px-3 py-1.5 bg-red-500/12 border-b border-red-500/25 flex items-center justify-between text-[11.5px] text-red-300 shrink-0">
          <span className="flex items-center gap-2 font-medium">
            <ShieldAlert size={13} />
            PRODUCTION GUARDRAIL ACTIVE — {conn.name}
            {conn.readOnly ? ' (Read-Only Enforced)' : ' (Write Guard: High-Risk AST Confirmation Enabled)'}
          </span>
          {conn.readOnly && (
            <span className="inline-flex items-center gap-1 font-mono text-[10.5px] px-1.5 py-0.5 rounded bg-red-500/20">
              <Lock size={10} /> READ-ONLY
            </span>
          )}
        </div>
      )}

      {/* SQL IDE Action Toolbar */}
      <div
        className="h-[38px] shrink-0 px-3 border-b flex items-center justify-between gap-2"
        style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
      >
        <div className="flex items-center gap-1.5">
          <button
            id="btn-run-sql"
            onClick={() => runQuery()}
            disabled={running}
            className="lh-btn lh-btn-primary !h-[26px]"
          >
            {running ? <Loader2 size={13} className="animate-spin" /> : <Play size={12} fill="currentColor" />}
            <span>Run</span>
            <kbd className="text-[10px] opacity-80 font-mono ml-0.5">⌘↵</kbd>
          </button>

          {running && (
            <button onClick={handleCancel} className="lh-btn lh-btn-danger !h-[26px]">
              <Square size={11} fill="currentColor" />
              Cancel
            </button>
          )}

          <button id="btn-explain-sql" onClick={handleExplain} disabled={running} className="lh-btn !h-[26px]" title="Visual Execution Plan Analyzer">
            <Cpu size={13} />
            Explain Plan
          </button>

          <button onClick={handleFormat} className="lh-btn !h-[26px]" title="Format SQL">
            <Sparkles size={13} />
            Format
          </button>

          <button onClick={handleSaveScript} className="lh-btn !h-[26px]" title="Save to Local Library">
            <Save size={13} />
            Save
          </button>
        </div>

        <div className="flex items-center gap-3 text-[11.5px]" style={{ color: 'var(--text-muted)' }}>
          {canInlineEdit && (
            <span className="text-emerald-400 font-mono text-[10.5px]">Double-click cell to edit</span>
          )}
          <div className="flex items-center gap-1.5">
            <span>Fetch Limit:</span>
            <select
              value={maxRows}
              onChange={(e) => setMaxRows(Number(e.target.value))}
              className="lh-input !h-[24px] !w-[92px] !text-[11.5px] font-mono"
            >
              <option value={200}>200</option>
              <option value={1000}>1,000</option>
              <option value={10000}>10,000</option>
              <option value={50000}>50,000</option>
            </select>
          </div>
        </div>
      </div>

      {/* Top Pane: Monaco SQL Editor */}
      <div style={{ height: `${editorHeightPct}%` }} className="min-h-[120px] relative">
        <Editor
          height="100%"
          defaultLanguage="sql"
          theme={theme === 'dark' ? 'linkhub-obsidian' : 'vs'}
          value={sql}
          onChange={(v) => {
            const val = v ?? '';
            setSql(val);
            updateTabSql(tab.id, val);
          }}
          onMount={handleEditorMount}
          options={{
            fontFamily: "'JetBrains Mono', monospace",
            fontSize: 13,
            lineHeight: 21,
            minimap: { enabled: false },
            padding: { top: 12, bottom: 12 },
            scrollBeyondLastLine: false,
            smoothScrolling: true,
            cursorBlinking: 'smooth',
            automaticLayout: true,
            renderLineHighlight: 'all',
            tabSize: 2,
          }}
        />
      </div>

      {/* Horizontal Splitter */}
      <div
        onMouseDown={startSplitResize}
        className="h-[5px] shrink-0 cursor-row-resize border-y hover:bg-sky-400/40 transition-colors"
        style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
      />

      {/* Bottom Pane: Results / Visual EXPLAIN / Messages */}
      <div className="flex-1 min-h-0 flex flex-col">
        <div
          className="h-[32px] shrink-0 px-3 border-b flex items-center gap-4 text-[11.5px]"
          style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
        >
          {[
            { id: 'results', label: result ? `Results (${result.rows.length})` : 'Results' },
            { id: 'explain', label: explainTree ? 'Execution Plan (Visual)' : 'Execution Plan' },
            { id: 'messages', label: errorMsg ? 'Messages (1 Error)' : 'Messages' },
          ].map((bt) => (
            <button
              key={bt.id}
              onClick={() => setBottomTab(bt.id as typeof bottomTab)}
              className={`h-full border-b-2 font-medium transition-colors cursor-pointer ${
                bottomTab === bt.id ? 'border-sky-400 text-sky-400' : 'border-transparent'
              }`}
              style={bottomTab !== bt.id ? { color: 'var(--text-muted)' } : undefined}
            >
              {bt.label}
            </button>
          ))}
        </div>

        <div className="flex-1 min-h-0">
          {bottomTab === 'results' &&
            (result ? (
              result.columns.length > 0 ? (
                <VirtualDataGrid result={result} editable={canInlineEdit} onCellEdit={handleCellEdit} />
              ) : (
                <div className="p-5 font-mono text-[12.5px] text-emerald-400">
                  {result.message || `Done (${result.affectedRows} rows affected in ${result.executionTimeMs}ms)`}
                </div>
              )
            ) : (
              <div
                className="h-full flex flex-col items-center justify-center gap-2 text-[12.5px]"
                style={{ color: 'var(--text-muted)' }}
              >
                <Terminal size={22} className="opacity-40" />
                <span>Press Run (⌘↵) to stream results from {conn?.name || 'database'}</span>
              </div>
            ))}

          {bottomTab === 'explain' &&
            (explainTree ? (
              <ExplainPlanVisualizer plan={explainTree} />
            ) : (
              <div className="p-5 text-[12px]" style={{ color: 'var(--text-muted)' }}>
                Click <strong>Explain Plan</strong> in the toolbar to visualize the query planner tree and full-table-scan diagnostics.
              </div>
            ))}

          {bottomTab === 'messages' && (
            <div className="p-4 font-mono text-[12px] overflow-auto h-full">
              {errorMsg ? (
                <div className="p-3 rounded-lg bg-red-500/10 border border-red-500/30 text-red-300 whitespace-pre-wrap">
                  {errorMsg}
                </div>
              ) : result ? (
                <div className="text-emerald-400">
                  [OK] {result.statementType} completed in {result.executionTimeMs}ms (fetch {result.fetchTimeMs}ms).
                  {result.message ? ` ${result.message}` : ''}
                </div>
              ) : (
                <span style={{ color: 'var(--text-muted)' }}>No diagnostic messages yet.</span>
              )}
            </div>
          )}
        </div>
      </div>

      {/* High-Risk SQL Safety Guardrail Confirmation Modal */}
      {pendingGuard && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/65 backdrop-blur-[3px] p-4">
          <div
            role="dialog"
            aria-modal="true"
            className="w-full max-w-[520px] rounded-xl border overflow-hidden lh-elevated animate-fade-in"
            style={{ borderColor: 'rgba(239, 68, 68, 0.45)' }}
          >
            <div className="px-5 py-3.5 bg-red-500/15 border-b border-red-500/25 flex items-center gap-2.5 text-red-300">
              <AlertTriangle size={18} />
              <div>
                <div className="text-[14px] font-semibold">High-Risk SQL Intercepted ({pendingGuard.report.riskLevel})</div>
                <div className="text-[11px] opacity-85">
                  AST Safety Guardrail paused {pendingGuard.report.statementType} on {conn?.name} ({conn?.environment})
                </div>
              </div>
            </div>
            <div className="p-5 space-y-3 text-[12.5px]">
              <ul className="space-y-1.5 text-red-300">
                {pendingGuard.report.warnings.map((w, i) => (
                  <li key={i} className="flex items-start gap-2">
                    <span className="mt-1 w-1.5 h-1.5 rounded-full bg-red-400 shrink-0" />
                    <span>{w}</span>
                  </li>
                ))}
              </ul>
              <pre
                className="p-3 rounded-lg border font-mono text-[11.5px] max-h-[140px] overflow-auto"
                style={{ backgroundColor: 'var(--bg-canvas)', borderColor: 'var(--border-subtle)' }}
              >
                {pendingGuard.sqlToRun}
              </pre>
            </div>
            <div
              className="px-5 py-3 border-t flex items-center justify-end gap-2"
              style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
            >
              <button onClick={() => setPendingGuard(null)} className="lh-btn lh-btn-subtle">
                Abort Execution
              </button>
              <button
                onClick={() => runQuery(pendingGuard.sqlToRun, true)}
                className="lh-btn lh-btn-danger font-semibold"
              >
                I Understand — Execute Anyway
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
