import { useMemo, useState } from 'react';
import {
  ChevronDown,
  ChevronRight,
  Clock,
  Cloud,
  Columns3,
  Cpu,
  Database,
  FileCode2,
  Folder,
  Layers,
  Lock,
  Pencil,
  Play,
  Plus,
  RefreshCw,
  Search,
  ShieldCheck,
  Table2,
  Terminal,
  Trash2,
} from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore, type SidebarPanel } from '../store/useWorkspaceStore';
import type { ConnectionProfile } from '../types/linkhub';

export function SidebarExplorer() {
  const {
    activePanel,
    setActivePanel,
    connections,
    scripts,
    history,
    auditLogs,
    auditChainIntact,
    expandedConnections,
    databasesByConn,
    tablesByConnDb,
    toggleExpandConnection,
    loadTablesForDb,
    openConnectionWorkspace,
    openTablePreview,
    openTableStructure,
    openConnectionModal,
    openTab,
    refreshConnections,
    refreshScripts,
    refreshAudit,
    setVaultModalOpen,
    notify,
  } = useWorkspaceStore();

  const [filter, setFilter] = useState('');
  const [sidebarWidth, setSidebarWidth] = useState(278);

  const groupedConnections = useMemo(() => {
    const q = filter.trim().toLowerCase();
    const filtered = q
      ? connections.filter(
          (c) =>
            c.name.toLowerCase().includes(q) ||
            c.type.toLowerCase().includes(q) ||
            c.groupName.toLowerCase().includes(q) ||
            c.host.toLowerCase().includes(q)
        )
      : connections;

    const groups = new Map<string, ConnectionProfile[]>();
    for (const c of filtered) {
      const g = c.groupName || 'Default';
      if (!groups.has(g)) groups.set(g, []);
      groups.get(g)!.push(c);
    }
    return Array.from(groups.entries());
  }, [connections, filter]);

  const handleDeleteConn = async (conn: ConnectionProfile) => {
    if (!window.confirm(`Delete connection "${conn.name}" and wipe its stored secrets?`)) return;
    try {
      await api.deleteConnection(conn.id);
      await refreshConnections();
      notify('info', `Deleted "${conn.name}"`);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Delete failed');
    }
  };

  const handleDeleteScript = async (id: string) => {
    await api.deleteScript(id);
    await refreshScripts();
    notify('info', 'Script deleted');
  };

  const startResize = (e: React.MouseEvent) => {
    e.preventDefault();
    const startX = e.clientX;
    const startW = sidebarWidth;
    const onMove = (mv: MouseEvent) => {
      setSidebarWidth(Math.max(220, Math.min(440, startW + mv.clientX - startX)));
    };
    const onUp = () => {
      window.removeEventListener('mousemove', onMove);
      window.removeEventListener('mouseup', onUp);
    };
    window.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onUp);
  };

  const railItems: { id: SidebarPanel; icon: typeof Database; label: string }[] = [
    { id: 'connections', icon: Database, label: 'Connections' },
    { id: 'scripts', icon: FileCode2, label: 'Saved Scripts' },
    { id: 'history', icon: Clock, label: 'Query History' },
    { id: 'security', icon: ShieldCheck, label: 'Security & Audit' },
  ];

  return (
    <aside className="flex shrink-0 h-full select-none">
      {/* Ultra-slim Activity Rail */}
      <nav
        className="w-[46px] shrink-0 border-r flex flex-col items-center py-2.5 gap-1.5"
        style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
      >
        {railItems.map((item) => {
          const Icon = item.icon;
          const active = activePanel === item.id;
          return (
            <button
              key={item.id}
              id={`rail-${item.id}`}
              onClick={() => setActivePanel(item.id)}
              title={item.label}
              className={`w-[34px] h-[34px] rounded-lg flex items-center justify-center transition-colors cursor-pointer relative ${
                active ? 'text-sky-400 bg-sky-500/12' : 'hover:bg-white/[0.05]'
              }`}
              style={!active ? { color: 'var(--text-muted)' } : undefined}
            >
              {active && <span className="absolute left-0 top-2 bottom-2 w-[2px] rounded-r bg-sky-400" />}
              <Icon size={17} />
            </button>
          );
        })}
      </nav>

      {/* Resizable Explorer Panel */}
      <div
        style={{
          width: `${sidebarWidth}px`,
          backgroundColor: 'var(--bg-surface)',
          borderColor: 'var(--border-subtle)',
        }}
        className="h-full border-r flex flex-col min-w-0 relative"
      >
        {/* CONNECTIONS PANEL */}
        {activePanel === 'connections' && (
          <>
            <div className="px-3 pt-2.5 pb-2 border-b space-y-2" style={{ borderColor: 'var(--border-subtle)' }}>
              <div className="flex items-center justify-between">
                <span className="text-[11px] font-semibold uppercase tracking-wider" style={{ color: 'var(--text-muted)' }}>
                  Connections ({connections.length})
                </span>
                <div className="flex items-center gap-0.5">
                  <button onClick={() => refreshConnections()} className="lh-btn !h-[22px] !px-1.5" title="Refresh">
                    <RefreshCw size={12} />
                  </button>
                  <button onClick={() => openConnectionModal(null)} className="lh-btn !h-[22px] !px-1.5" title="Add Connection">
                    <Plus size={13} />
                  </button>
                </div>
              </div>
              <div className="relative flex items-center">
                <Search size={12} className="absolute left-2.5 pointer-events-none" style={{ color: 'var(--text-muted)' }} />
                <input
                  value={filter}
                  onChange={(e) => setFilter(e.target.value)}
                  placeholder="Filter hosts, engines..."
                  className="lh-input !h-[27px] !pl-7 !text-[12px]"
                />
              </div>
            </div>

            <div className="flex-1 overflow-y-auto p-2 space-y-3">
              {groupedConnections.map(([group, items]) => (
                <div key={group} className="space-y-0.5">
                  <div
                    className="px-2 py-1 text-[10.5px] font-semibold uppercase tracking-wider flex items-center gap-1.5"
                    style={{ color: 'var(--text-muted)' }}
                  >
                    <Folder size={11} />
                    {group}
                  </div>
                  {items.map((conn) => {
                    const expanded = !!expandedConnections[conn.id];
                    const dbs = databasesByConn[conn.id] || [];
                    return (
                      <div key={conn.id}>
                        <div
                          className="group flex items-center justify-between px-2 py-1.5 rounded-md hover:bg-sky-500/[0.08] transition-colors cursor-pointer"
                          onClick={() =>
                            conn.category === 'RDBMS'
                              ? toggleExpandConnection(conn)
                              : openConnectionWorkspace(conn)
                          }
                        >
                          <div className="flex items-center gap-1.5 min-w-0">
                            {conn.category === 'RDBMS' ? (
                              expanded ? (
                                <ChevronDown size={13} style={{ color: 'var(--text-muted)' }} className="shrink-0" />
                              ) : (
                                <ChevronRight size={13} style={{ color: 'var(--text-muted)' }} className="shrink-0" />
                              )
                            ) : (
                              <span className="w-[13px] shrink-0" />
                            )}
                            <ConnTypeIcon conn={conn} />
                            <span className="text-[12.5px] font-medium truncate" style={{ color: 'var(--text-primary)' }}>
                              {conn.name}
                            </span>
                            {conn.readOnly && <Lock size={10} className="text-amber-400 shrink-0" />}
                          </div>

                          <div
                            className="hidden group-hover:flex items-center gap-0.5 shrink-0"
                            onClick={(e) => e.stopPropagation()}
                          >
                            <button
                              onClick={() => openConnectionWorkspace(conn)}
                              className="p-1 rounded hover:bg-sky-500/20 text-sky-400 cursor-pointer"
                              title="Open Console / Query"
                            >
                              <Play size={11} />
                            </button>
                            <button
                              onClick={() => openConnectionModal(conn)}
                              className="p-1 rounded hover:bg-white/10 cursor-pointer"
                              style={{ color: 'var(--text-secondary)' }}
                              title="Edit"
                            >
                              <Pencil size={11} />
                            </button>
                            <button
                              onClick={() => handleDeleteConn(conn)}
                              className="p-1 rounded hover:bg-red-500/20 text-red-400 cursor-pointer"
                              title="Delete"
                            >
                              <Trash2 size={11} />
                            </button>
                          </div>
                        </div>

                        {/* Expanded Databases & Tables Tree */}
                        {expanded && conn.category === 'RDBMS' && (
                          <div className="ml-4 pl-2 border-l space-y-1 my-1" style={{ borderColor: 'var(--border-subtle)' }}>
                            {dbs.map((db) => {
                              const tables = tablesByConnDb[`${conn.id}::${db}`] || [];
                              return (
                                <div key={db}>
                                  <div
                                    onClick={() => loadTablesForDb(conn.id, db)}
                                    className="flex items-center justify-between px-1.5 py-1 rounded text-[11.5px] hover:bg-white/[0.04] cursor-pointer"
                                    style={{ color: 'var(--text-secondary)' }}
                                  >
                                    <span className="font-mono truncate">{db}</span>
                                    <span className="text-[10px] font-mono" style={{ color: 'var(--text-muted)' }}>
                                      {tables.length}
                                    </span>
                                  </div>
                                  <div className="ml-2 space-y-0.5">
                                    {tables.map((tbl) => (
                                      <div
                                        key={tbl.name}
                                        className="group/tbl flex items-center justify-between px-1.5 py-1 rounded hover:bg-sky-500/10 cursor-pointer"
                                        onClick={() => openTablePreview(conn, db, tbl)}
                                      >
                                        <div className="flex items-center gap-1.5 min-w-0">
                                          <Table2 size={12} className="text-sky-400/80 shrink-0" />
                                          <span className="font-mono text-[11.5px] truncate">{tbl.name}</span>
                                        </div>
                                        <div className="flex items-center gap-1">
                                          {tbl.rowCount !== null && (
                                            <span
                                              className="text-[10px] font-mono tabular-nums group-hover/tbl:hidden"
                                              style={{ color: 'var(--text-muted)' }}
                                            >
                                              {tbl.rowCount.toLocaleString()}
                                            </span>
                                          )}
                                          <button
                                            onClick={(e) => {
                                              e.stopPropagation();
                                              openTableStructure(conn, db, tbl);
                                            }}
                                            className="hidden group-hover/tbl:inline-flex p-0.5 rounded hover:bg-sky-500/20 text-sky-400 cursor-pointer"
                                            title="Inspect Table Schema & DDL"
                                          >
                                            <Columns3 size={12} />
                                          </button>
                                        </div>
                                      </div>
                                    ))}
                                  </div>
                                </div>
                              );
                            })}
                          </div>
                        )}
                      </div>
                    );
                  })}
                </div>
              ))}
            </div>
          </>
        )}

        {/* SAVED SCRIPTS PANEL */}
        {activePanel === 'scripts' && (
          <>
            <div className="px-3 py-2.5 border-b flex items-center justify-between" style={{ borderColor: 'var(--border-subtle)' }}>
              <span className="text-[11px] font-semibold uppercase tracking-wider" style={{ color: 'var(--text-muted)' }}>
                Saved Scripts ({scripts.length})
              </span>
              <button onClick={() => refreshScripts()} className="lh-btn !h-[22px] !px-1.5">
                <RefreshCw size={12} />
              </button>
            </div>
            <div className="flex-1 overflow-y-auto p-2 space-y-1">
              {scripts.map((s) => (
                <div
                  key={s.id}
                  onClick={() => {
                    const targetConnId = s.connectionId || connections[0]?.id;
                    if (targetConnId) {
                      openTab({
                        kind: 'sql',
                        title: s.title,
                        connectionId: targetConnId,
                        sql: s.content,
                        scriptId: s.id,
                      });
                    }
                  }}
                  className="group p-2 rounded-lg border border-transparent hover:border-sky-500/25 hover:bg-sky-500/[0.06] cursor-pointer transition-colors"
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[12px] font-medium truncate">{s.title}</span>
                    <button
                      onClick={(e) => {
                        e.stopPropagation();
                        handleDeleteScript(s.id);
                      }}
                      className="hidden group-hover:inline-flex text-red-400 p-0.5 cursor-pointer"
                    >
                      <Trash2 size={11} />
                    </button>
                  </div>
                  <div className="text-[10.5px] font-mono truncate mt-0.5" style={{ color: 'var(--text-muted)' }}>
                    {s.folder} · {s.content.replace(/\s+/g, ' ').slice(0, 60)}
                  </div>
                </div>
              ))}
            </div>
          </>
        )}

        {/* QUERY HISTORY PANEL */}
        {activePanel === 'history' && (
          <>
            <div className="px-3 py-2.5 border-b flex items-center justify-between" style={{ borderColor: 'var(--border-subtle)' }}>
              <span className="text-[11px] font-semibold uppercase tracking-wider" style={{ color: 'var(--text-muted)' }}>
                Execution History
              </span>
            </div>
            <div className="flex-1 overflow-y-auto p-2 space-y-1.5">
              {history.length === 0 ? (
                <div className="p-4 text-center text-[12px]" style={{ color: 'var(--text-muted)' }}>
                  Run a query to populate history.
                </div>
              ) : (
                history.map((h) => (
                  <div
                    key={h.id}
                    onClick={() =>
                      openTab({
                        kind: 'sql',
                        title: `${h.statementType} · ${h.connectionName}`,
                        connectionId: h.connectionId,
                        database: h.databaseName || undefined,
                        sql: h.sqlText,
                      })
                    }
                    className="p-2 rounded-lg border hover:border-sky-500/30 cursor-pointer transition-colors"
                    style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
                  >
                    <div className="flex items-center justify-between text-[10.5px] font-mono mb-1">
                      <span className={h.success ? 'text-emerald-400' : 'text-red-400'}>
                        {h.statementType} · {h.executionTimeMs}ms
                      </span>
                      <span style={{ color: 'var(--text-muted)' }}>{h.rowCount} rows</span>
                    </div>
                    <div className="font-mono text-[11px] line-clamp-2" style={{ color: 'var(--text-secondary)' }}>
                      {h.sqlText}
                    </div>
                  </div>
                ))
              )}
            </div>
          </>
        )}

        {/* SECURITY & AUDIT PANEL */}
        {activePanel === 'security' && (
          <>
            <div className="px-3 py-2.5 border-b flex items-center justify-between" style={{ borderColor: 'var(--border-subtle)' }}>
              <span className="text-[11px] font-semibold uppercase tracking-wider" style={{ color: 'var(--text-muted)' }}>
                Audit Trail
              </span>
              <button onClick={() => refreshAudit()} className="lh-btn !h-[22px] !px-1.5">
                <RefreshCw size={12} />
              </button>
            </div>
            <div className="p-2.5 space-y-2 border-b" style={{ borderColor: 'var(--border-subtle)' }}>
              <div
                className={`p-2.5 rounded-lg border text-[11.5px] flex items-center justify-between ${
                  auditChainIntact
                    ? 'bg-emerald-500/10 border-emerald-500/25 text-emerald-300'
                    : 'bg-red-500/10 border-red-500/30 text-red-300'
                }`}
              >
                <span className="flex items-center gap-1.5 font-medium">
                  <ShieldCheck size={14} />
                  {auditChainIntact ? 'SHA-256 Chain Verified' : 'Integrity Warning'}
                </span>
                <button
                  onClick={() => setVaultModalOpen(true)}
                  className="text-[10.5px] underline cursor-pointer"
                >
                  Vault
                </button>
              </div>
            </div>
            <div className="flex-1 overflow-y-auto p-2 space-y-1.5">
              {auditLogs.map((a) => (
                <div
                  key={a.id}
                  className="p-2 rounded-lg border text-[11px]"
                  style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
                >
                  <div className="flex items-center justify-between font-mono text-[10px] mb-0.5">
                    <span className="font-semibold text-sky-400">{a.action}</span>
                    <span
                      className={
                        a.riskLevel === 'CRITICAL'
                          ? 'text-red-400'
                          : a.riskLevel === 'HIGH'
                          ? 'text-amber-400'
                          : 'text-emerald-400'
                      }
                    >
                      {a.riskLevel}
                    </span>
                  </div>
                  <div style={{ color: 'var(--text-primary)' }}>{a.summary}</div>
                  {a.detail && (
                    <div className="font-mono text-[10px] truncate mt-0.5" style={{ color: 'var(--text-muted)' }}>
                      {a.detail}
                    </div>
                  )}
                  <div className="font-mono text-[9.5px] mt-1 opacity-60 truncate">
                    #{a.id} · {a.entryHash.slice(0, 16)}…
                  </div>
                </div>
              ))}
            </div>
          </>
        )}

        {/* Drag Resize Handle */}
        <div
          onMouseDown={startResize}
          className="absolute top-0 right-0 bottom-0 w-[4px] cursor-col-resize hover:bg-sky-400/50 transition-colors"
        />
      </div>
    </aside>
  );
}

function ConnTypeIcon({ conn }: { conn: ConnectionProfile }) {
  if (conn.category === 'SSH') return <Terminal size={13} className="text-emerald-400 shrink-0" />;
  if (conn.category === 'OBJECT_STORAGE') return <Cloud size={13} className="text-sky-400 shrink-0" />;
  if (conn.category === 'VECTOR') return <Cpu size={13} className="text-sky-400 shrink-0" />;
  if (conn.category === 'NOSQL') return <Layers size={13} className="text-amber-400 shrink-0" />;
  return (
    <Database
      size={13}
      className="shrink-0"
      style={{ color: conn.environment === 'PROD' ? '#ef4444' : '#38bdf8' }}
    />
  );
}
