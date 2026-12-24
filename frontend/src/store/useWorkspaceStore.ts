import { create } from 'zustand';
import { api } from '../lib/api';
import type {
  AuditLogEntry,
  ConnectionProfile,
  DatabaseObjectSummary,
  QueryHistoryEntry,
  SavedScript,
  SystemHealth,
  VaultStatus,
  WorkspaceTab,
} from '../types/linkhub';

export type SidebarPanel = 'connections' | 'scripts' | 'history' | 'security';

interface WorkspaceState {
  theme: 'dark' | 'light';
  activePanel: SidebarPanel;
  maskSensitiveData: boolean;
  commandPaletteOpen: boolean;
  connectionModalOpen: boolean;
  editingConnection: ConnectionProfile | null;
  vaultModalOpen: boolean;
  dataTransferModal: { open: boolean; connectionId?: string; database?: string; tableName?: string };

  health: SystemHealth | null;
  vaultStatus: VaultStatus | null;
  connections: ConnectionProfile[];
  scripts: SavedScript[];
  history: QueryHistoryEntry[];
  auditLogs: AuditLogEntry[];
  auditChainIntact: boolean;

  expandedConnections: Record<string, boolean>;
  databasesByConn: Record<string, string[]>;
  tablesByConnDb: Record<string, DatabaseObjectSummary[]>;

  tabs: WorkspaceTab[];
  activeTabId: string | null;
  bootstrapped: boolean;

  toast: { id: number; type: 'info' | 'success' | 'error'; message: string } | null;

  toggleTheme: () => void;
  setActivePanel: (panel: SidebarPanel) => void;
  toggleMaskSensitiveData: () => void;
  setCommandPaletteOpen: (open: boolean) => void;
  openConnectionModal: (editing?: ConnectionProfile | null) => void;
  closeConnectionModal: () => void;
  setVaultModalOpen: (open: boolean) => void;
  openDataTransferModal: (opts?: { connectionId?: string; database?: string; tableName?: string }) => void;
  closeDataTransferModal: () => void;
  notify: (type: 'info' | 'success' | 'error', message: string) => void;

  bootstrap: () => Promise<void>;
  refreshConnections: () => Promise<void>;
  refreshScripts: () => Promise<void>;
  refreshHistory: () => Promise<void>;
  refreshAudit: () => Promise<void>;
  refreshVault: () => Promise<void>;

  toggleExpandConnection: (conn: ConnectionProfile) => Promise<void>;
  loadTablesForDb: (connectionId: string, database: string) => Promise<void>;

  openTab: (tab: Omit<WorkspaceTab, 'id'> & { id?: string }) => void;
  closeTab: (tabId: string) => void;
  setActiveTab: (tabId: string) => void;
  updateTabSql: (tabId: string, sql: string) => void;
  openConnectionWorkspace: (conn: ConnectionProfile) => void;
  openTablePreview: (conn: ConnectionProfile, database: string, table: DatabaseObjectSummary) => void;
  openTableStructure: (conn: ConnectionProfile, database: string, table: DatabaseObjectSummary) => void;
  openErDiagram: (conn: ConnectionProfile, database?: string) => void;
  openSchemaDiff: () => void;
}

export const useWorkspaceStore = create<WorkspaceState>((set, get) => ({
  theme: 'dark',
  activePanel: 'connections',
  maskSensitiveData: true,
  commandPaletteOpen: false,
  connectionModalOpen: false,
  editingConnection: null,
  vaultModalOpen: false,
  dataTransferModal: { open: false },

  health: null,
  vaultStatus: null,
  connections: [],
  scripts: [],
  history: [],
  auditLogs: [],
  auditChainIntact: true,

  expandedConnections: {},
  databasesByConn: {},
  tablesByConnDb: {},

  tabs: [],
  activeTabId: null,
  toast: null,
  bootstrapped: false,

  toggleTheme: () => {
    const next = get().theme === 'dark' ? 'light' : 'dark';
    document.documentElement.classList.toggle('dark', next === 'dark');
    set({ theme: next });
  },

  setActivePanel: (panel) => {
    set({ activePanel: panel });
    if (panel === 'history') get().refreshHistory();
    if (panel === 'security') get().refreshAudit();
    if (panel === 'scripts') get().refreshScripts();
  },

  toggleMaskSensitiveData: () => {
    const next = !get().maskSensitiveData;
    set({ maskSensitiveData: next });
    get().notify('info', next ? 'PII Privacy Masking enabled' : 'PII Privacy Masking disabled');
  },

  setCommandPaletteOpen: (open) => set({ commandPaletteOpen: open }),
  openConnectionModal: (editing = null) => set({ connectionModalOpen: true, editingConnection: editing }),
  closeConnectionModal: () => set({ connectionModalOpen: false, editingConnection: null }),
  setVaultModalOpen: (open) => set({ vaultModalOpen: open }),

  notify: (type, message) => {
    const id = Date.now();
    set({ toast: { id, type, message } });
    setTimeout(() => {
      if (get().toast?.id === id) set({ toast: null });
    }, 3600);
  },

  bootstrap: async () => {
    if (get().bootstrapped) return;
    set({ bootstrapped: true });
    try {
      const [health, connections, scripts, audit] = await Promise.all([
        api.getHealth(),
        api.listConnections(),
        api.listScripts(),
        api.getAuditLogs(50),
      ]);
      set({
        health,
        vaultStatus: health.vault,
        connections,
        scripts,
        auditLogs: audit.entries,
        auditChainIntact: audit.chainIntact,
      });

      // Auto-expand the primary non-read-only RDBMS connection and open a runnable analytics SQL tab
      if (connections.length > 0 && get().tabs.length === 0) {
        const preferred =
          connections.find((c) => c.category === 'RDBMS' && !c.readOnly) ||
          connections.find((c) => c.category === 'RDBMS') ||
          connections[0];
        if (preferred.category === 'RDBMS') {
          await get().toggleExpandConnection(preferred);
          const starterScript =
            scripts.find(
              (s) =>
                s.connectionId === preferred.id &&
                !s.title.toLowerCase().includes('blocked') &&
                s.content.toUpperCase().includes('SELECT')
            ) ||
            scripts.find((s) => s.content.toUpperCase().includes('SELECT'));
          get().openTab({
            id: `starter-${preferred.id}`,
            kind: 'sql',
            title: starterScript ? starterScript.title : `${preferred.name} — Query`,
            connectionId: preferred.id,
            database: preferred.databaseName || 'main',
            sql:
              starterScript?.content ||
              'SELECT id, full_name, email, phone_number, tier, region FROM users ORDER BY id ASC LIMIT 100;',
            scriptId: starterScript?.id,
          });
        }
      }
    } catch (e) {
      set({ bootstrapped: false });
      get().notify('error', e instanceof Error ? e.message : 'Failed to connect to LinkHub Java engine');
    }
  },

  refreshConnections: async () => {
    const connections = await api.listConnections();
    set({ connections });
  },

  refreshScripts: async () => {
    const scripts = await api.listScripts();
    set({ scripts });
  },

  refreshHistory: async () => {
    const history = await api.listHistory(undefined, 100);
    set({ history });
  },

  refreshAudit: async () => {
    const audit = await api.getAuditLogs(100);
    set({ auditLogs: audit.entries, auditChainIntact: audit.chainIntact });
  },

  refreshVault: async () => {
    const vaultStatus = await api.getVaultStatus();
    set({ vaultStatus });
  },

  toggleExpandConnection: async (conn) => {
    const cur = !!get().expandedConnections[conn.id];
    if (cur) {
      set((s) => ({ expandedConnections: { ...s.expandedConnections, [conn.id]: false } }));
      return;
    }
    set((s) => ({ expandedConnections: { ...s.expandedConnections, [conn.id]: true } }));
    if (conn.category === 'RDBMS') {
      try {
        const dbs = await api.listDatabases(conn.id);
        set((s) => ({ databasesByConn: { ...s.databasesByConn, [conn.id]: dbs } }));
        if (dbs.length > 0) {
          const defaultDb = dbs.includes(conn.databaseName) ? conn.databaseName : dbs[0];
          await get().loadTablesForDb(conn.id, defaultDb);
        }
      } catch (e) {
        get().notify('error', e instanceof Error ? e.message : 'Failed to load databases');
      }
    }
  },

  loadTablesForDb: async (connectionId, database) => {
    try {
      const tables = await api.listTables(connectionId, database);
      set((s) => ({
        tablesByConnDb: { ...s.tablesByConnDb, [`${connectionId}::${database}`]: tables },
      }));
    } catch (e) {
      get().notify('error', e instanceof Error ? e.message : 'Failed to load tables');
    }
  },

  openTab: (tab) => {
    const id = tab.id || `${tab.kind}-${tab.connectionId}-${Date.now()}`;
    const existing = get().tabs.find((t) => t.id === id);
    if (existing) {
      set({ activeTabId: existing.id });
      return;
    }
    const fullTab: WorkspaceTab = { ...tab, id };
    set((s) => ({ tabs: [...s.tabs, fullTab], activeTabId: id }));
  },

  closeTab: (tabId) => {
    set((s) => {
      const idx = s.tabs.findIndex((t) => t.id === tabId);
      const nextTabs = s.tabs.filter((t) => t.id !== tabId);
      let nextActive = s.activeTabId;
      if (s.activeTabId === tabId) {
        nextActive = nextTabs[Math.max(0, idx - 1)]?.id ?? null;
      }
      return { tabs: nextTabs, activeTabId: nextActive };
    });
  },

  setActiveTab: (tabId) => set({ activeTabId: tabId }),

  updateTabSql: (tabId, sql) => {
    set((s) => ({
      tabs: s.tabs.map((t) => (t.id === tabId ? { ...t, sql } : t)),
    }));
  },

  openConnectionWorkspace: (conn) => {
    if (conn.category === 'SSH') {
      get().openTab({
        id: `ssh-${conn.id}`,
        kind: 'ssh',
        title: `${conn.name} (SSH)`,
        connectionId: conn.id,
      });
    } else if (conn.category === 'OBJECT_STORAGE') {
      get().openTab({
        id: `storage-${conn.id}`,
        kind: 'object-storage',
        title: `${conn.name} (${conn.type === 'ALIYUN_OSS' ? 'OSS' : 'COS'})`,
        connectionId: conn.id,
      });
    } else if (conn.category === 'NOSQL') {
      get().openTab({
        id: `nosql-${conn.id}`,
        kind: 'nosql',
        title: `${conn.name} (${conn.type})`,
        connectionId: conn.id,
      });
    } else if (conn.category === 'VECTOR') {
      get().openTab({
        id: `vector-${conn.id}`,
        kind: 'vector',
        title: `${conn.name} (${conn.type})`,
        connectionId: conn.id,
      });
    } else {
      get().openTab({
        kind: 'sql',
        title: `${conn.name} — SQL`,
        connectionId: conn.id,
        database: conn.databaseName || 'main',
        sql: `-- Connected to ${conn.name} (${conn.type} · ${conn.environment})\nSELECT 1 AS status;\n`,
      });
    }
  },

  openTablePreview: (conn, database, table) => {
    let sql: string;
    if (conn.type === 'SQLSERVER') {
      const safe = `[${table.name.replace(/\]/g, ']]')}]`;
      sql = `SELECT TOP 200 * FROM ${safe};`;
    } else if (conn.type === 'ORACLE') {
      const safe = `"${table.name.replace(/"/g, '""')}"`;
      sql = `SELECT * FROM ${safe} FETCH FIRST 200 ROWS ONLY;`;
    } else if (
      conn.type === 'MYSQL' ||
      conn.type === 'TIDB' ||
      conn.type === 'OCEANBASE' ||
      conn.type === 'CLICKHOUSE'
    ) {
      const safe = `\`${table.name.replace(/`/g, '``')}\``;
      sql = `SELECT * FROM ${safe} LIMIT 200;`;
    } else {
      const safe = `"${table.name.replace(/"/g, '""')}"`;
      sql = `SELECT * FROM ${safe} LIMIT 200;`;
    }
    get().openTab({
      id: `preview-${conn.id}-${database}-${table.name}`,
      kind: 'sql',
      title: table.name,
      connectionId: conn.id,
      database,
      tableName: table.name,
      sql,
    });
  },

  openTableStructure: (conn, database, table) => {
    get().openTab({
      id: `struct-${conn.id}-${database}-${table.name}`,
      kind: 'table-structure',
      title: `${table.name} · Schema`,
      connectionId: conn.id,
      database,
      tableName: table.name,
    });
  },

  openErDiagram: (conn, database) => {
    const db = database || conn.databaseName || 'main';
    get().openTab({
      id: `er-${conn.id}-${db}`,
      kind: 'er-diagram',
      title: `${conn.name} · ER`,
      connectionId: conn.id,
      database: db,
    });
  },

  openSchemaDiff: () => {
    const first = get().connections.find((c) => c.category === 'RDBMS');
    get().openTab({
      id: 'studio-schema-diff',
      kind: 'schema-diff',
      title: 'Schema Diff & Sync',
      connectionId: first?.id || '',
    });
  },

  openDataTransferModal: (opts) => set({ dataTransferModal: { open: true, ...opts } }),
  closeDataTransferModal: () => set({ dataTransferModal: { open: false } }),
}));
