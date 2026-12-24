import { useEffect, useRef, useState } from 'react';
import { Terminal } from '@xterm/xterm';
import { FitAddon } from '@xterm/addon-fit';
import { WebLinksAddon } from '@xterm/addon-web-links';
import '@xterm/xterm/css/xterm.css';
import Editor from '@monaco-editor/react';
import {
  Activity,
  ChevronRight,
  FileText,
  Folder,
  FolderPlus,
  HardDrive,
  RefreshCw,
  Save,
  Trash2,
  X,
} from 'lucide-react';
import { api, getWebSocketSshUrl } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';
import type { ServerMetrics, SshFileEntry, WorkspaceTab } from '../types/linkhub';

export function SshWorkbench({ tab }: { tab: WorkspaceTab }) {
  const { notify, theme } = useWorkspaceStore();
  const termContainerRef = useRef<HTMLDivElement>(null);
  const termRef = useRef<Terminal | null>(null);
  const wsRef = useRef<WebSocket | null>(null);
  const resizeObserverRef = useRef<ResizeObserver | null>(null);

  const [connected, setConnected] = useState(false);
  const [metrics, setMetrics] = useState<ServerMetrics | null>(null);
  const [showSftp, setShowSftp] = useState(true);
  const [sftpPath, setSftpPath] = useState('.');
  const [entries, setEntries] = useState<SshFileEntry[]>([]);
  const [sftpLoading, setSftpLoading] = useState(false);
  const [openFile, setOpenFile] = useState<{ path: string; content: string } | null>(null);
  const [savingFile, setSavingFile] = useState(false);

  const connectTerminal = () => {
    if (!termContainerRef.current) return;
    resizeObserverRef.current?.disconnect();
    resizeObserverRef.current = null;
    wsRef.current?.close();
    termRef.current?.dispose();

    const term = new Terminal({
      fontFamily: "'JetBrains Mono', monospace",
      fontSize: 13,
      lineHeight: 1.35,
      cursorBlink: true,
      theme: {
        background: '#0a0d12',
        foreground: '#e2e8f0',
        cursor: '#38bdf8',
        selectionBackground: 'rgba(56, 189, 248, 0.25)',
        black: '#0f172a',
        brightBlack: '#475569',
        cyan: '#38bdf8',
        green: '#10b981',
        yellow: '#f59e0b',
        red: '#ef4444',
      },
    });
    const fitAddon = new FitAddon();
    term.loadAddon(fitAddon);
    term.loadAddon(new WebLinksAddon());
    term.open(termContainerRef.current);
    try { fitAddon.fit(); } catch { /* container may be hidden */ }
    termRef.current = term;

    term.writeln('\x1b[36m[LinkHub SSH Engine]\x1b[0m Establishing encrypted SSH session...');

    const ws = new WebSocket(getWebSocketSshUrl(tab.connectionId, term.cols, term.rows));
    wsRef.current = ws;

    ws.onmessage = (evt) => {
      try {
        const msg = JSON.parse(evt.data);
        if (msg.type === 'connected') {
          setConnected(true);
          term.writeln(`\x1b[32m[Connected]\x1b[0m Authenticated to ${msg.host}\r\n`);
        } else if (msg.type === 'output') {
          term.write(msg.data);
        } else if (msg.type === 'error') {
          term.writeln(`\r\n\x1b[31m[Error]\x1b[0m ${msg.message}`);
        } else if (msg.type === 'closed') {
          setConnected(false);
          term.writeln('\r\n\x1b[33m[Session Closed]\x1b[0m');
        }
      } catch {
        term.write(evt.data);
      }
    };

    ws.onclose = () => setConnected(false);

    term.onData((data) => {
      if (ws.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ type: 'input', data }));
      }
    });

    const ro = new ResizeObserver(() => {
      if (termRef.current !== term) return;
      try {
        fitAddon.fit();
        if (ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: 'resize', cols: term.cols, rows: term.rows }));
        }
      } catch {
        // Ignore transient resize errors while tab is unmounting
      }
    });
    ro.observe(termContainerRef.current);
    resizeObserverRef.current = ro;
  };

  const loadMetrics = async () => {
    try {
      const m = await api.getServerMetrics(tab.connectionId);
      setMetrics(m);
    } catch {
      // Optional telemetry
    }
  };

  const loadSftp = async (targetPath = sftpPath) => {
    setSftpLoading(true);
    try {
      const list = await api.listSftpDir(tab.connectionId, targetPath);
      setEntries(list);
      setSftpPath(targetPath);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'SFTP listing failed');
    } finally {
      setSftpLoading(false);
    }
  };

  useEffect(() => {
    connectTerminal();
    loadMetrics();
    loadSftp('.');
    return () => {
      resizeObserverRef.current?.disconnect();
      resizeObserverRef.current = null;
      wsRef.current?.close();
      wsRef.current = null;
      termRef.current?.dispose();
      termRef.current = null;
    };
  }, [tab.connectionId]);

  const handleOpenEntry = async (entry: SshFileEntry) => {
    if (entry.directory) {
      loadSftp(entry.path);
    } else {
      try {
        const file = await api.readSftpFile(tab.connectionId, entry.path);
        setOpenFile(file);
      } catch (e) {
        notify('error', e instanceof Error ? e.message : 'Cannot preview file');
      }
    }
  };

  const handleSaveRemoteFile = async () => {
    if (!openFile) return;
    setSavingFile(true);
    try {
      await api.writeSftpFile(tab.connectionId, openFile.path, openFile.content);
      notify('success', `Saved ${openFile.path} over SFTP`);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'SFTP write failed');
    } finally {
      setSavingFile(false);
    }
  };

  const handleMkdir = async () => {
    const name = window.prompt('New folder name:');
    if (!name?.trim()) return;
    const base = sftpPath === '.' || sftpPath === '/' ? '' : sftpPath;
    try {
      await api.mkdirSftp(tab.connectionId, `${base}/${name.trim()}`);
      loadSftp(sftpPath);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to create remote directory');
    }
  };

  const handleDeleteEntry = async (entry: SshFileEntry) => {
    if (!window.confirm(`Delete remote ${entry.directory ? 'folder' : 'file'} "${entry.path}"?`)) return;
    try {
      await api.deleteSftp(tab.connectionId, entry.path, entry.directory);
      loadSftp(sftpPath);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to delete remote path');
    }
  };

  return (
    <div className="flex flex-col h-full min-h-0">
      {/* Live Server Telemetry Header */}
      <div
        className="h-[38px] shrink-0 px-3 border-b flex items-center justify-between text-[11.5px]"
        style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
      >
        <div className="flex items-center gap-4 tabular-nums overflow-x-auto">
          <span className="flex items-center gap-1.5 font-medium">
            <span className={`w-2 h-2 rounded-full ${connected ? 'bg-emerald-400' : 'bg-amber-400'}`} />
            {metrics?.hostname || tab.title}
          </span>
          {metrics && (
            <>
              <span className="flex items-center gap-1 font-mono" style={{ color: 'var(--text-secondary)' }}>
                <Activity size={12} className="text-sky-400" />
                Load {metrics.load1m.toFixed(2)} / {metrics.load5m.toFixed(2)}
              </span>
              <span className="font-mono" style={{ color: 'var(--text-secondary)' }}>
                RAM {metrics.memoryUsedMb}/{metrics.memoryTotalMb} MB
              </span>
              <span className="flex items-center gap-1 font-mono" style={{ color: 'var(--text-secondary)' }}>
                <HardDrive size={12} className="text-emerald-400" />
                Disk {metrics.diskSummary} ({metrics.diskUsagePercent}%)
              </span>
            </>
          )}
        </div>

        <div className="flex items-center gap-1.5 shrink-0">
          <button onClick={loadMetrics} className="lh-btn !h-[24px]" title="Refresh Server Telemetry">
            <RefreshCw size={12} />
          </button>
          <button onClick={connectTerminal} className="lh-btn lh-btn-subtle !h-[24px]">
            Reconnect
          </button>
          <button
            onClick={() => setShowSftp((s) => !s)}
            className={`lh-btn !h-[24px] ${showSftp ? '!text-sky-400 !bg-sky-500/12' : ''}`}
          >
            SFTP Browser
          </button>
        </div>
      </div>

      {/* Main Split: Terminal + SFTP */}
      <div className="flex-1 min-h-0 flex">
        <div className="flex-1 min-w-0 bg-[#0a0d12] p-2 overflow-hidden">
          <div ref={termContainerRef} className="w-full h-full" />
        </div>

        {showSftp && (
          <div
            className="w-[340px] shrink-0 border-l flex flex-col"
            style={{ backgroundColor: 'var(--bg-surface)', borderColor: 'var(--border-subtle)' }}
          >
            <div
              className="px-3 py-2 border-b flex items-center justify-between gap-2"
              style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
            >
              <span className="font-mono text-[11px] truncate" style={{ color: 'var(--text-secondary)' }}>
                SFTP: {sftpPath}
              </span>
              <div className="flex items-center gap-1">
                <button
                  onClick={() => {
                    const parent = sftpPath.includes('/')
                      ? sftpPath.slice(0, sftpPath.lastIndexOf('/')) || '/'
                      : '..';
                    loadSftp(parent);
                  }}
                  className="lh-btn !h-[22px] !px-1.5 font-mono text-[11px]"
                >
                  ..
                </button>
                <button onClick={handleMkdir} className="lh-btn !h-[22px] !px-1.5" title="New Folder">
                  <FolderPlus size={12} />
                </button>
                <button onClick={() => loadSftp(sftpPath)} className="lh-btn !h-[22px] !px-1.5">
                  <RefreshCw size={12} />
                </button>
              </div>
            </div>

            <div className="flex-1 overflow-y-auto p-1.5 space-y-0.5">
              {sftpLoading ? (
                <div className="p-4 text-center text-[11.5px]" style={{ color: 'var(--text-muted)' }}>
                  Loading remote directory...
                </div>
              ) : (
                entries.map((entry) => (
                  <div
                    key={entry.path}
                    onClick={() => handleOpenEntry(entry)}
                    className="group flex items-center justify-between px-2 py-1.5 rounded-md hover:bg-sky-500/10 cursor-pointer"
                  >
                    <div className="flex items-center gap-2 min-w-0">
                      {entry.directory ? (
                        <Folder size={13} className="text-sky-400 shrink-0" />
                      ) : (
                        <FileText size={13} style={{ color: 'var(--text-muted)' }} className="shrink-0" />
                      )}
                      <span className="font-mono text-[11.5px] truncate">{entry.name}</span>
                    </div>
                    <div className="flex items-center gap-2 shrink-0">
                      <span className="font-mono text-[10px]" style={{ color: 'var(--text-muted)' }}>
                        {entry.directory ? entry.permissions : formatSize(entry.size)}
                      </span>
                      <button
                        onClick={(e) => {
                          e.stopPropagation();
                          handleDeleteEntry(entry);
                        }}
                        className="hidden group-hover:inline-flex text-red-400 cursor-pointer"
                      >
                        <Trash2 size={11} />
                      </button>
                      {entry.directory && <ChevronRight size={11} style={{ color: 'var(--text-muted)' }} />}
                    </div>
                  </div>
                ))
              )}
            </div>
          </div>
        )}
      </div>

      {/* Inline SFTP Remote File Editor Modal */}
      {openFile && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/65 backdrop-blur-[2px] p-6">
          <div
            className="w-full max-w-[820px] h-[76vh] rounded-xl border flex flex-col overflow-hidden lh-elevated"
            style={{ borderColor: 'var(--border-strong)' }}
          >
            <div className="px-4 py-2.5 border-b flex items-center justify-between" style={{ borderColor: 'var(--border-subtle)' }}>
              <span className="font-mono text-[12px] font-medium truncate">{openFile.path}</span>
              <div className="flex items-center gap-2">
                <button onClick={handleSaveRemoteFile} disabled={savingFile} className="lh-btn lh-btn-primary">
                  <Save size={12} />
                  {savingFile ? 'Saving...' : 'Save via SFTP'}
                </button>
                <button onClick={() => setOpenFile(null)} className="lh-btn !px-1.5">
                  <X size={14} />
                </button>
              </div>
            </div>
            <div className="flex-1 min-h-0">
              <Editor
                height="100%"
                theme={theme === 'dark' ? 'vs-dark' : 'vs'}
                value={openFile.content}
                onChange={(v) => setOpenFile({ ...openFile, content: v ?? '' })}
                options={{ fontFamily: "'JetBrains Mono', monospace", fontSize: 13, minimap: { enabled: false } }}
              />
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

function formatSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}
