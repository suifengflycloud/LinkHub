import {
  ArrowLeftRight,
  Command,
  Eye,
  EyeOff,
  GitCompareArrows,
  Lock,
  Moon,
  Network,
  Plus,
  ShieldAlert,
  ShieldCheck,
  Sun,
  Unlock,
} from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';

export function TopCommandBar() {
  const {
    theme,
    toggleTheme,
    maskSensitiveData,
    toggleMaskSensitiveData,
    setCommandPaletteOpen,
    openConnectionModal,
    setVaultModalOpen,
    openErDiagram,
    openSchemaDiff,
    openDataTransferModal,
    vaultStatus,
    tabs,
    activeTabId,
    connections,
    refreshConnections,
    notify,
  } = useWorkspaceStore();

  const activeTab = tabs.find((t) => t.id === activeTabId);
  const activeConn = activeTab ? connections.find((c) => c.id === activeTab.connectionId) : null;
  const primaryRdbms =
    (activeConn?.category === 'RDBMS' ? activeConn : null) ||
    connections.find((c) => c.category === 'RDBMS') ||
    null;

  const handleToggleReadOnly = async () => {
    if (!activeConn) return;
    try {
      const updated = await api.toggleReadOnly(activeConn.id, !activeConn.readOnly);
      await refreshConnections();
      notify(
        'info',
        updated.readOnly
          ? `Read-Only guard enabled for ${updated.name}`
          : `Write access enabled for ${updated.name}`
      );
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to toggle read-only guard');
    }
  };

  return (
    <header
      className="h-[42px] shrink-0 flex items-center justify-between px-3 border-b select-none"
      style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
    >
      {/* Left: Brand & Active Connection Context */}
      <div className="flex items-center gap-3 min-w-0">
        <div className="flex items-center gap-2 pr-2 border-r" style={{ borderColor: 'var(--border-subtle)' }}>
          <div className="w-6 h-6 rounded-md flex items-center justify-center bg-[#0284c7] text-white shadow-sm">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.3">
              <path d="M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71" />
              <path d="M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71" />
            </svg>
          </div>
          <span className="font-semibold tracking-tight text-[13px]" style={{ color: 'var(--text-primary)' }}>
            LinkHub
          </span>
          <span
            className="text-[10px] font-mono px-1.5 py-0.5 rounded"
            style={{ backgroundColor: 'var(--bg-elevated)', color: 'var(--text-muted)' }}
          >
            PRO
          </span>
        </div>

        {activeConn && (
          <div className="flex items-center gap-2 min-w-0">
            <span
              className="w-2 h-2 rounded-full shrink-0"
              style={{
                backgroundColor:
                  activeConn.environment === 'PROD'
                    ? '#ef4444'
                    : activeConn.environment === 'STAGING'
                    ? '#f59e0b'
                    : '#10b981',
              }}
            />
            <span className="text-[12px] font-medium truncate max-w-[180px]" style={{ color: 'var(--text-primary)' }}>
              {activeConn.name}
            </span>
            <span
              className={`text-[10px] font-mono px-1.5 py-0.5 rounded font-semibold ${
                activeConn.environment === 'PROD'
                  ? 'bg-red-500/15 text-red-400'
                  : activeConn.environment === 'STAGING'
                  ? 'bg-amber-500/15 text-amber-400'
                  : 'bg-sky-500/15 text-sky-400'
              }`}
            >
              {activeConn.environment}
            </span>

            <button
              id="btn-toggle-readonly"
              onClick={handleToggleReadOnly}
              className={`lh-btn !h-[24px] !px-2 !text-[11px] ${
                activeConn.readOnly ? '!text-amber-400 !bg-amber-500/10' : ''
              }`}
              title="Toggle Read-Only Guardrail for active connection"
            >
              {activeConn.readOnly ? <Lock size={12} /> : <Unlock size={12} />}
              <span>{activeConn.readOnly ? 'Read-Only' : 'Read/Write'}</span>
            </button>
          </div>
        )}
      </div>

      {/* Center: Global Cmd+K Command Palette Trigger */}
      <button
        id="btn-command-palette"
        onClick={() => setCommandPaletteOpen(true)}
        className="hidden xl:flex items-center justify-between w-[290px] h-[28px] px-2.5 rounded-md border text-[12px] transition-colors cursor-pointer"
        style={{
          backgroundColor: 'var(--bg-canvas)',
          borderColor: 'var(--border-subtle)',
          color: 'var(--text-muted)',
        }}
      >
        <span className="flex items-center gap-2 truncate">
          <Command size={12} />
          <span>Search connections, SQL...</span>
        </span>
        <kbd
          className="text-[10px] font-mono px-1.5 py-0.5 rounded border"
          style={{ backgroundColor: 'var(--bg-surface)', borderColor: 'var(--border-subtle)' }}
        >
          ⌘K
        </kbd>
      </button>

      {/* Right: Phase 3 Studio Tools, Security Controls & New Connection */}
      <div className="flex items-center gap-1">
        {primaryRdbms && (
          <button
            id="btn-er-diagram"
            onClick={() => openErDiagram(primaryRdbms, activeTab?.database || primaryRdbms.databaseName || 'main')}
            className="lh-btn"
            title="Open Interactive ER Diagram"
          >
            <Network size={13} className="text-sky-400" />
            <span className="hidden lg:inline">ER</span>
          </button>
        )}

        <button
          id="btn-schema-diff"
          onClick={openSchemaDiff}
          className="lh-btn"
          title="Cross-Database Schema Diff & Migration Planner"
        >
          <GitCompareArrows size={13} className="text-sky-400" />
          <span className="hidden lg:inline">Diff</span>
        </button>

        <button
          id="btn-data-transfer"
          onClick={() =>
            openDataTransferModal({
              connectionId: primaryRdbms?.id,
              database: activeTab?.database || primaryRdbms?.databaseName || 'main',
              tableName: activeTab?.tableName,
            })
          }
          className="lh-btn"
          title="Batch Data Import / Export (CSV, JSON, SQL)"
        >
          <ArrowLeftRight size={13} className="text-emerald-400" />
          <span className="hidden xl:inline">Transfer</span>
        </button>

        <div className="w-px h-4 mx-0.5" style={{ backgroundColor: 'var(--border-subtle)' }} />

        <button
          id="btn-privacy-mask"
          onClick={toggleMaskSensitiveData}
          className={`lh-btn ${maskSensitiveData ? '!text-sky-400 !bg-sky-500/10' : ''}`}
          title={maskSensitiveData ? 'PII Privacy Masking Active' : 'PII Privacy Masking Off'}
        >
          {maskSensitiveData ? <EyeOff size={14} /> : <Eye size={14} />}
        </button>

        <button
          id="btn-vault-status"
          onClick={() => setVaultModalOpen(true)}
          className="lh-btn"
          title="AES-256-GCM Credential Vault Status"
        >
          {vaultStatus?.unlocked ? (
            <ShieldCheck size={14} className="text-emerald-400" />
          ) : (
            <ShieldAlert size={14} className="text-red-400" />
          )}
        </button>

        <button
          id="btn-theme-toggle"
          onClick={toggleTheme}
          className="lh-btn !px-2"
          title="Switch Dark / Light Studio Theme"
        >
          {theme === 'dark' ? <Sun size={14} /> : <Moon size={14} />}
        </button>

        <button
          id="btn-new-connection"
          onClick={() => openConnectionModal(null)}
          className="lh-btn lh-btn-primary ml-1"
        >
          <Plus size={14} />
          <span>New</span>
        </button>
      </div>
    </header>
  );
}
