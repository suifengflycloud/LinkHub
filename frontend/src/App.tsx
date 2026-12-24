import { useEffect } from 'react';
import {
  Cloud,
  Columns3,
  Cpu,
  Database,
  GitCompareArrows,
  Layers,
  Network,
  Plus,
  ShieldCheck,
  Terminal,
  X,
} from 'lucide-react';
import { CommandPalette } from './components/CommandPalette';
import { ConnectionModal } from './components/ConnectionModal';
import { DataTransferModal } from './components/DataTransferModal';
import { ErDiagramWorkbench } from './components/ErDiagramWorkbench';
import { NoSqlWorkbench } from './components/NoSqlWorkbench';
import { ObjectStorageWorkbench } from './components/ObjectStorageWorkbench';
import { SchemaDiffWorkbench } from './components/SchemaDiffWorkbench';
import { SidebarExplorer } from './components/SidebarExplorer';
import { SqlWorkbench } from './components/SqlWorkbench';
import { SshWorkbench } from './components/SshWorkbench';
import { TableStructureView } from './components/TableStructureView';
import { TopCommandBar } from './components/TopCommandBar';
import { VaultModal } from './components/VaultModal';
import { VectorWorkbench } from './components/VectorWorkbench';
import { useWorkspaceStore } from './store/useWorkspaceStore';
import type { WorkspaceTab } from './types/linkhub';

export default function App() {
  const {
    bootstrap,
    tabs,
    activeTabId,
    setActiveTab,
    closeTab,
    connections,
    health,
    vaultStatus,
    maskSensitiveData,
    openConnectionModal,
    openConnectionWorkspace,
    toast,
  } = useWorkspaceStore();

  useEffect(() => {
    bootstrap();
  }, [bootstrap]);

  const activeTab = tabs.find((t) => t.id === activeTabId) || null;

  return (
    <div className="h-screen w-screen flex flex-col overflow-hidden" style={{ backgroundColor: 'var(--bg-canvas)' }}>
      <TopCommandBar />

      <div className="flex-1 min-h-0 flex overflow-hidden">
        <SidebarExplorer />

        {/* Main Multi-Tab Studio Canvas */}
        <main className="flex-1 min-w-0 flex flex-col overflow-hidden">
          {/* IDE Tab Strip */}
          {tabs.length > 0 && (
            <div
              className="h-[34px] shrink-0 flex items-center overflow-x-auto border-b px-1.5 gap-1 select-none"
              style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
            >
              {tabs.map((tab) => {
                const isActive = tab.id === activeTabId;
                return (
                  <div
                    key={tab.id}
                    onClick={() => setActiveTab(tab.id)}
                    className={`group h-[26px] max-w-[220px] px-2.5 rounded-md flex items-center gap-1.5 text-[12px] cursor-pointer transition-colors shrink-0 ${
                      isActive ? 'font-medium' : 'hover:bg-white/[0.04]'
                    }`}
                    style={
                      isActive
                        ? {
                            backgroundColor: 'var(--bg-surface)',
                            color: 'var(--text-primary)',
                            boxShadow: 'var(--specular-top)',
                            border: '1px solid var(--border-subtle)',
                          }
                        : { color: 'var(--text-muted)' }
                    }
                  >
                    <TabIcon tab={tab} />
                    <span className="truncate">{tab.title}</span>
                    <button
                      onClick={(e) => {
                        e.stopPropagation();
                        closeTab(tab.id);
                      }}
                      className="ml-1 p-0.5 rounded opacity-55 hover:opacity-100 hover:bg-white/10 cursor-pointer"
                    >
                      <X size={11} />
                    </button>
                  </div>
                );
              })}
            </div>
          )}

          {/* Active Workbench Pane */}
          <div className="flex-1 min-h-0 relative">
            {activeTab ? (
              <div key={activeTab.id} className="h-full w-full">
                {activeTab.kind === 'sql' && <SqlWorkbench tab={activeTab} />}
                {activeTab.kind === 'table-structure' && <TableStructureView tab={activeTab} />}
                {activeTab.kind === 'ssh' && <SshWorkbench tab={activeTab} />}
                {activeTab.kind === 'nosql' && <NoSqlWorkbench tab={activeTab} />}
                {activeTab.kind === 'vector' && <VectorWorkbench tab={activeTab} />}
                {activeTab.kind === 'object-storage' && <ObjectStorageWorkbench tab={activeTab} />}
                {activeTab.kind === 'er-diagram' && <ErDiagramWorkbench tab={activeTab} />}
                {activeTab.kind === 'schema-diff' && <SchemaDiffWorkbench />}
              </div>
            ) : (
              <div className="h-full flex flex-col items-center justify-center p-8 text-center">
                <div className="max-w-[460px] space-y-5">
                  <div className="space-y-1.5">
                    <h1 className="text-[22px] font-semibold tracking-tight" style={{ color: 'var(--text-primary)' }}>
                      LinkHub Studio
                    </h1>
                    <p className="text-[13px] leading-relaxed" style={{ color: 'var(--text-secondary)' }}>
                      Unified high-performance client for relational databases, NoSQL, vector engines, and SSH infrastructure.
                    </p>
                  </div>

                  <div className="flex items-center justify-center gap-2.5">
                    <button onClick={() => openConnectionModal(null)} className="lh-btn lh-btn-primary !h-[34px] !px-4">
                      <Plus size={14} />
                      New Connection
                    </button>
                    {connections[0] && (
                      <button
                        onClick={() => openConnectionWorkspace(connections[0])}
                        className="lh-btn lh-btn-subtle !h-[34px] !px-4"
                      >
                        Open {connections[0].name}
                      </button>
                    )}
                  </div>

                  <div
                    className="pt-4 border-t grid grid-cols-3 gap-3 text-[11.5px] font-mono"
                    style={{ borderColor: 'var(--border-subtle)', color: 'var(--text-muted)' }}
                  >
                    <div>⌘K Command Search</div>
                    <div>⌘↵ Execute SQL</div>
                    <div>AES-256-GCM Vault</div>
                  </div>
                </div>
              </div>
            )}
          </div>
        </main>
      </div>

      {/* Bottom Desktop Status Bar */}
      <footer
        className="h-[24px] shrink-0 px-3 border-t flex items-center justify-between text-[11px] font-mono select-none"
        style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)', color: 'var(--text-muted)' }}
      >
        <div className="flex items-center gap-4">
          <span className="flex items-center gap-1.5">
            <span className={`w-1.5 h-1.5 rounded-full ${health?.status === 'UP' ? 'bg-emerald-400' : 'bg-amber-400'}`} />
            {health ? `Java ${health.javaVersion} · Virtual Threads` : 'Connecting Engine...'}
          </span>
          {health && (
            <span className="tabular-nums">
              Heap {health.heapUsedMb}/{health.heapMaxMb} MB
            </span>
          )}
        </div>
        <div className="flex items-center gap-4">
          <span className="flex items-center gap-1 text-emerald-400/90">
            <ShieldCheck size={11} />
            {vaultStatus?.cipherSuite || 'AES-256-GCM'}
          </span>
          <span>SQLite WAL + FTS5</span>
          <span>{maskSensitiveData ? 'PII Masking: ON' : 'PII Masking: OFF'}</span>
        </div>
      </footer>

      {/* Global Overlays */}
      <ConnectionModal />
      <CommandPalette />
      <VaultModal />
      <DataTransferModal />

      {/* Crisp Toast Notification */}
      {toast && (
        <div
          className={`fixed bottom-9 right-4 z-50 px-3.5 py-2 rounded-lg border text-[12px] font-medium shadow-xl animate-fade-in ${
            toast.type === 'error'
              ? 'bg-red-950/95 border-red-500/40 text-red-200'
              : toast.type === 'success'
              ? 'bg-emerald-950/95 border-emerald-500/40 text-emerald-200'
              : 'bg-slate-900/95 border-sky-500/35 text-slate-100'
          }`}
        >
          {toast.message}
        </div>
      )}
    </div>
  );
}

function TabIcon({ tab }: { tab: WorkspaceTab }) {
  if (tab.kind === 'ssh') return <Terminal size={12} className="text-emerald-400 shrink-0" />;
  if (tab.kind === 'object-storage') return <Cloud size={12} className="text-sky-400 shrink-0" />;
  if (tab.kind === 'er-diagram') return <Network size={12} className="text-sky-400 shrink-0" />;
  if (tab.kind === 'schema-diff') return <GitCompareArrows size={12} className="text-amber-400 shrink-0" />;
  if (tab.kind === 'table-structure') return <Columns3 size={12} className="text-amber-400 shrink-0" />;
  if (tab.kind === 'nosql') return <Layers size={12} className="text-amber-400 shrink-0" />;
  if (tab.kind === 'vector') return <Cpu size={12} className="text-sky-400 shrink-0" />;
  return <Database size={12} className="text-sky-400 shrink-0" />;
}
