import { useEffect, useState } from 'react';
import { ArrowRight, Check, Columns3, Copy, FileCode2, KeyRound, Link2, RefreshCw } from 'lucide-react';
import { api } from '../lib/api';
import type { TableDetails, WorkspaceTab } from '../types/linkhub';

export function TableStructureView({ tab }: { tab: WorkspaceTab }) {
  const [details, setDetails] = useState<TableDetails | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [subTab, setSubTab] = useState<'columns' | 'indexes' | 'fks' | 'ddl'>('columns');
  const [copied, setCopied] = useState(false);

  const load = async () => {
    if (!tab.tableName) return;
    setLoading(true);
    setError(null);
    try {
      const data = await api.getTableDetails(tab.connectionId, tab.tableName, tab.database, tab.schema);
      setDetails(data);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to inspect schema');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    load();
  }, [tab.connectionId, tab.tableName, tab.database]);

  if (loading) {
    return (
      <div className="flex items-center justify-center h-full text-[12.5px]" style={{ color: 'var(--text-muted)' }}>
        Inspecting schema metadata for {tab.tableName}...
      </div>
    );
  }

  if (error || !details) {
    return (
      <div className="p-6 text-red-400 text-[12.5px]">
        {error || 'No table details available.'}
      </div>
    );
  }

  return (
    <div className="flex flex-col h-full" style={{ backgroundColor: 'var(--bg-surface)' }}>
      {/* Header */}
      <div
        className="px-4 py-2.5 border-b flex items-center justify-between"
        style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
      >
        <div className="flex items-center gap-3">
          <h2 className="text-[14px] font-semibold font-mono" style={{ color: 'var(--text-primary)' }}>
            {details.tableName}
          </h2>
          <span className="text-[11px] font-mono px-2 py-0.5 rounded bg-sky-500/12 text-sky-400">
            {details.columns.length} cols
          </span>
          {details.estimatedRows !== null && (
            <span className="text-[11px] font-mono tabular-nums" style={{ color: 'var(--text-muted)' }}>
              ~{details.estimatedRows.toLocaleString()} rows
            </span>
          )}
        </div>
        <button onClick={load} className="lh-btn lh-btn-subtle">
          <RefreshCw size={12} />
          Refresh
        </button>
      </div>

      {/* Sub-navigation */}
      <div className="flex items-center gap-1 px-4 pt-2 border-b" style={{ borderColor: 'var(--border-subtle)' }}>
        {[
          { id: 'columns', label: `Columns (${details.columns.length})`, icon: Columns3 },
          { id: 'indexes', label: `Indexes (${details.indexes.length})`, icon: KeyRound },
          { id: 'fks', label: `Foreign Keys (${details.foreignKeys.length})`, icon: Link2 },
          { id: 'ddl', label: 'DDL Script', icon: FileCode2 },
        ].map((item) => {
          const Icon = item.icon;
          const active = subTab === item.id;
          return (
            <button
              key={item.id}
              onClick={() => setSubTab(item.id as typeof subTab)}
              className={`flex items-center gap-1.5 px-3 py-2 text-[12px] font-medium border-b-2 transition-colors cursor-pointer ${
                active ? 'border-sky-400 text-sky-400' : 'border-transparent'
              }`}
              style={!active ? { color: 'var(--text-secondary)' } : undefined}
            >
              <Icon size={13} />
              {item.label}
            </button>
          );
        })}
      </div>

      {/* Body */}
      <div className="flex-1 overflow-auto p-4">
        {subTab === 'columns' && (
          <div className="rounded-lg border overflow-hidden" style={{ borderColor: 'var(--border-subtle)' }}>
            <table className="w-full text-left border-collapse">
              <thead>
                <tr
                  className="text-[11px] font-mono uppercase border-b"
                  style={{ backgroundColor: 'var(--bg-rail)', color: 'var(--text-muted)' }}
                >
                  <th className="py-2 px-3">Column</th>
                  <th className="py-2 px-3">Type</th>
                  <th className="py-2 px-3">Nullable</th>
                  <th className="py-2 px-3">Default</th>
                  <th className="py-2 px-3">Flags</th>
                </tr>
              </thead>
              <tbody>
                {details.columns.map((c) => (
                  <tr
                    key={c.name}
                    className="border-b last:border-b-0 hover:bg-sky-500/[0.04]"
                    style={{ borderColor: 'var(--border-subtle)' }}
                  >
                    <td className="py-2 px-3 font-mono text-[12px] font-medium flex items-center gap-1.5">
                      {c.primaryKey && <KeyRound size={12} className="text-amber-400 shrink-0" />}
                      {c.name}
                    </td>
                    <td className="py-2 px-3 font-mono text-[12px] text-sky-400">
                      {c.typeName}
                      {c.size > 0 && c.size < 65535 ? `(${c.size})` : ''}
                    </td>
                    <td className="py-2 px-3 text-[12px]" style={{ color: 'var(--text-secondary)' }}>
                      {c.nullable ? 'YES' : 'NOT NULL'}
                    </td>
                    <td className="py-2 px-3 font-mono text-[11.5px]" style={{ color: 'var(--text-muted)' }}>
                      {c.defaultValue ?? '—'}
                    </td>
                    <td className="py-2 px-3 flex items-center gap-1.5">
                      {c.primaryKey && (
                        <span className="text-[10px] font-mono px-1.5 py-0.5 rounded bg-amber-500/15 text-amber-400">
                          PK
                        </span>
                      )}
                      {c.autoIncrement && (
                        <span className="text-[10px] font-mono px-1.5 py-0.5 rounded bg-emerald-500/15 text-emerald-400">
                          AUTO
                        </span>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}

        {subTab === 'indexes' && (
          <div className="space-y-2">
            {details.indexes.length === 0 ? (
              <p style={{ color: 'var(--text-muted)' }}>No secondary indexes defined.</p>
            ) : (
              details.indexes.map((idx) => (
                <div
                  key={idx.name}
                  className="p-3 rounded-lg border flex items-center justify-between"
                  style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
                >
                  <div>
                    <div className="font-mono text-[12.5px] font-medium">{idx.name}</div>
                    <div className="font-mono text-[11.5px] mt-0.5" style={{ color: 'var(--text-muted)' }}>
                      ({idx.columns.join(', ')})
                    </div>
                  </div>
                  <div className="flex items-center gap-2">
                    {idx.unique && (
                      <span className="text-[10px] font-mono px-1.5 py-0.5 rounded bg-sky-500/15 text-sky-400">
                        UNIQUE
                      </span>
                    )}
                    <span className="text-[10px] font-mono px-1.5 py-0.5 rounded bg-slate-500/15" style={{ color: 'var(--text-secondary)' }}>
                      {idx.type}
                    </span>
                  </div>
                </div>
              ))
            )}
          </div>
        )}

        {subTab === 'fks' && (
          <div className="space-y-2">
            {details.foreignKeys.length === 0 ? (
              <p style={{ color: 'var(--text-muted)' }}>No foreign key constraints defined on this table.</p>
            ) : (
              details.foreignKeys.map((fk, idx) => (
                <div
                  key={idx}
                  className="p-3 rounded-lg border flex items-center gap-3 font-mono text-[12px]"
                  style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
                >
                  <span className="text-sky-400">{fk.columnName}</span>
                  <ArrowRight size={13} style={{ color: 'var(--text-muted)' }} />
                  <span className="text-emerald-400">
                    {fk.referencedTable}.{fk.referencedColumn}
                  </span>
                </div>
              ))
            )}
          </div>
        )}

        {subTab === 'ddl' && (
          <div className="relative">
            <button
              onClick={async () => {
                await navigator.clipboard.writeText(details.ddl || '');
                setCopied(true);
                setTimeout(() => setCopied(false), 1200);
              }}
              className="lh-btn lh-btn-subtle absolute top-2.5 right-2.5"
            >
              {copied ? <Check size={12} className="text-emerald-400" /> : <Copy size={12} />}
              {copied ? 'Copied' : 'Copy DDL'}
            </button>
            <pre
              className="p-4 rounded-lg border font-mono text-[12px] leading-relaxed overflow-auto"
              style={{
                backgroundColor: 'var(--bg-canvas)',
                borderColor: 'var(--border-subtle)',
                color: 'var(--text-primary)',
              }}
            >
              {details.ddl}
            </pre>
          </div>
        )}
      </div>
    </div>
  );
}
