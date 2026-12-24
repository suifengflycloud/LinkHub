import { useEffect, useState } from 'react';
import {
  ArrowLeftRight,
  Clock,
  Database,
  EyeOff,
  FileCode2,
  GitCompareArrows,
  Lock,
  Network,
  Plus,
  Search,
  Sun,
} from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';
import type { GlobalSearchHit } from '../types/linkhub';

export function CommandPalette() {
  const {
    commandPaletteOpen,
    setCommandPaletteOpen,
    connections,
    scripts,
    openConnectionWorkspace,
    openTab,
    openConnectionModal,
    openErDiagram,
    openSchemaDiff,
    openDataTransferModal,
    toggleMaskSensitiveData,
    toggleTheme,
    setVaultModalOpen,
  } = useWorkspaceStore();

  const [query, setQuery] = useState('');
  const [hits, setHits] = useState<GlobalSearchHit[]>([]);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        setCommandPaletteOpen(!commandPaletteOpen);
      } else if (e.key === 'Escape' && commandPaletteOpen) {
        setCommandPaletteOpen(false);
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [commandPaletteOpen, setCommandPaletteOpen]);

  useEffect(() => {
    if (!commandPaletteOpen) {
      setQuery('');
      setHits([]);
      return;
    }
    if (!query.trim()) {
      setHits([]);
      return;
    }
    let cancelled = false;
    const timer = setTimeout(async () => {
      try {
        const res = await api.globalSearch(query);
        if (!cancelled) setHits(res);
      } catch {
        if (!cancelled) setHits([]);
      }
    }, 120);
    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [query, commandPaletteOpen]);

  if (!commandPaletteOpen) return null;

  const handleSelectHit = (hit: GlobalSearchHit) => {
    if (hit.kind === 'CONNECTION') {
      const conn = connections.find((c) => c.id === hit.id);
      if (conn) openConnectionWorkspace(conn);
    } else if (hit.kind === 'SCRIPT') {
      const script = scripts.find((s) => s.id === hit.id);
      const targetConnId = script?.connectionId || connections[0]?.id;
      if (script && targetConnId) {
        openTab({
          kind: 'sql',
          title: script.title,
          connectionId: targetConnId,
          sql: script.content,
          scriptId: script.id,
        });
      }
    } else if (hit.kind === 'HISTORY' && hit.connectionId) {
      openTab({
        kind: 'sql',
        title: hit.title,
        connectionId: hit.connectionId,
        sql: hit.snippet,
      });
    }
    setCommandPaletteOpen(false);
  };

  return (
    <div
      className="fixed inset-0 z-50 flex items-start justify-center pt-[12vh] bg-black/55 backdrop-blur-[2px] px-4"
      onClick={() => setCommandPaletteOpen(false)}
    >
      <div
        className="w-full max-w-[580px] rounded-xl border overflow-hidden lh-elevated animate-fade-in"
        style={{ borderColor: 'var(--border-strong)' }}
        onClick={(e) => e.stopPropagation()}
      >
        <div className="flex items-center gap-2.5 px-4 h-[46px] border-b" style={{ borderColor: 'var(--border-subtle)' }}>
          <Search size={15} className="text-sky-400 shrink-0" />
          <input
            autoFocus
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Search connections, SQL scripts, history (SQLite FTS5)..."
            className="flex-1 bg-transparent outline-none text-[13.5px]"
            style={{ color: 'var(--text-primary)' }}
          />
          <kbd
            className="text-[10px] font-mono px-1.5 py-0.5 rounded border"
            style={{ borderColor: 'var(--border-subtle)', color: 'var(--text-muted)' }}
          >
            ESC
          </kbd>
        </div>

        <div className="max-h-[380px] overflow-y-auto p-2 space-y-1">
          {query.trim() ? (
            hits.length === 0 ? (
              <div className="py-8 text-center text-[12px]" style={{ color: 'var(--text-muted)' }}>
                No matching connections, scripts, or SQL history found.
              </div>
            ) : (
              hits.map((hit) => (
                <button
                  key={`${hit.kind}-${hit.id}`}
                  onClick={() => handleSelectHit(hit)}
                  className="w-full text-left px-3 py-2 rounded-lg flex items-start gap-2.5 hover:bg-sky-500/10 transition-colors cursor-pointer"
                >
                  {hit.kind === 'CONNECTION' ? (
                    <Database size={14} className="text-sky-400 mt-0.5 shrink-0" />
                  ) : hit.kind === 'SCRIPT' ? (
                    <FileCode2 size={14} className="text-emerald-400 mt-0.5 shrink-0" />
                  ) : (
                    <Clock size={14} className="text-amber-400 mt-0.5 shrink-0" />
                  )}
                  <div className="min-w-0 flex-1">
                    <div className="flex items-center justify-between gap-2">
                      <span className="text-[12.5px] font-medium truncate">{hit.title}</span>
                      <span className="text-[10px] font-mono shrink-0" style={{ color: 'var(--text-muted)' }}>
                        {hit.subtitle}
                      </span>
                    </div>
                    {hit.snippet && (
                      <div className="text-[11px] font-mono truncate mt-0.5" style={{ color: 'var(--text-muted)' }}>
                        {hit.snippet}
                      </div>
                    )}
                  </div>
                </button>
              ))
            )
          ) : (
            <>
              <div className="px-2.5 py-1 text-[10.5px] font-medium uppercase tracking-wider" style={{ color: 'var(--text-muted)' }}>
                Quick Actions
              </div>
              <button
                onClick={() => {
                  setCommandPaletteOpen(false);
                  openConnectionModal(null);
                }}
                className="w-full text-left px-3 py-2 rounded-lg flex items-center gap-2.5 hover:bg-sky-500/10 cursor-pointer"
              >
                <Plus size={14} className="text-sky-400" />
                <span>Create New Database / Vector / OSS / SSH Connection</span>
              </button>
              <button
                onClick={() => {
                  setCommandPaletteOpen(false);
                  const firstDb = connections.find((c) => c.category === 'RDBMS');
                  if (firstDb) openErDiagram(firstDb, firstDb.databaseName || 'main');
                }}
                className="w-full text-left px-3 py-2 rounded-lg flex items-center gap-2.5 hover:bg-sky-500/10 cursor-pointer"
              >
                <Network size={14} className="text-sky-400" />
                <span>Open Interactive ER Diagram Studio</span>
              </button>
              <button
                onClick={() => {
                  setCommandPaletteOpen(false);
                  openSchemaDiff();
                }}
                className="w-full text-left px-3 py-2 rounded-lg flex items-center gap-2.5 hover:bg-sky-500/10 cursor-pointer"
              >
                <GitCompareArrows size={14} className="text-amber-400" />
                <span>Open Cross-Database Schema Diff & Migration Planner</span>
              </button>
              <button
                onClick={() => {
                  setCommandPaletteOpen(false);
                  openDataTransferModal();
                }}
                className="w-full text-left px-3 py-2 rounded-lg flex items-center gap-2.5 hover:bg-sky-500/10 cursor-pointer"
              >
                <ArrowLeftRight size={14} className="text-emerald-400" />
                <span>Batch Data Import / Export (CSV, JSON, SQL Dump)</span>
              </button>
              <button
                onClick={() => {
                  setCommandPaletteOpen(false);
                  toggleMaskSensitiveData();
                }}
                className="w-full text-left px-3 py-2 rounded-lg flex items-center gap-2.5 hover:bg-sky-500/10 cursor-pointer"
              >
                <EyeOff size={14} className="text-sky-400" />
                <span>Toggle Sensitive PII Data Masking</span>
              </button>
              <button
                onClick={() => {
                  setCommandPaletteOpen(false);
                  setVaultModalOpen(true);
                }}
                className="w-full text-left px-3 py-2 rounded-lg flex items-center gap-2.5 hover:bg-sky-500/10 cursor-pointer"
              >
                <Lock size={14} className="text-emerald-400" />
                <span>Manage AES-256-GCM Credential Vault</span>
              </button>
              <button
                onClick={() => {
                  setCommandPaletteOpen(false);
                  toggleTheme();
                }}
                className="w-full text-left px-3 py-2 rounded-lg flex items-center gap-2.5 hover:bg-sky-500/10 cursor-pointer"
              >
                <Sun size={14} className="text-amber-400" />
                <span>Switch Dark / Light Studio Theme</span>
              </button>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
