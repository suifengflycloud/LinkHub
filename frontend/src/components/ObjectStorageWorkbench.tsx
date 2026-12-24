import { useEffect, useRef, useState } from 'react';
import Editor from '@monaco-editor/react';
import {
  Check,
  ChevronRight,
  Cloud,
  Copy,
  Eye,
  FileText,
  Folder,
  FolderPlus,
  Link2,
  Plus,
  RefreshCw,
  Save,
  Trash2,
  Upload,
  X,
} from 'lucide-react';
import { api } from '../lib/api';
import { useWorkspaceStore } from '../store/useWorkspaceStore';
import type { ObjectBucketInfo, ObjectEntry, PresignedUrlResult, WorkspaceTab } from '../types/linkhub';

export function ObjectStorageWorkbench({ tab }: { tab: WorkspaceTab }) {
  const { notify, theme, connections } = useWorkspaceStore();
  const conn = connections.find((c) => c.id === tab.connectionId);
  const fileInputRef = useRef<HTMLInputElement>(null);

  const [buckets, setBuckets] = useState<ObjectBucketInfo[]>([]);
  const [selectedBucket, setSelectedBucket] = useState<string>('');
  const [prefix, setPrefix] = useState<string>('');
  const [entries, setEntries] = useState<ObjectEntry[]>([]);
  const [truncated, setTruncated] = useState(false);
  const [nextToken, setNextToken] = useState<string | null>(null);
  const [loadingBuckets, setLoadingBuckets] = useState(false);
  const [loadingObjects, setLoadingObjects] = useState(false);
  const [uploading, setUploading] = useState(false);

  const [preview, setPreview] = useState<{
    bucket: string;
    key: string;
    kind: 'text' | 'image';
    mimeType?: string;
    content?: string;
    base64?: string;
  } | null>(null);
  const [savingPreview, setSavingPreview] = useState(false);

  const [presignModal, setPresignModal] = useState<PresignedUrlResult | null>(null);
  const [copiedUrl, setCopiedUrl] = useState(false);

  const loadBuckets = async (resetSelection = false) => {
    setLoadingBuckets(true);
    try {
      const list = await api.listObjectBuckets(tab.connectionId);
      setBuckets(list);
      if (list.length > 0 && (resetSelection || !selectedBucket)) {
        setSelectedBucket(list[0].name);
      } else if (list.length === 0) {
        setSelectedBucket('');
      }
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to load buckets');
    } finally {
      setLoadingBuckets(false);
    }
  };

  const loadObjects = async (bucket: string, targetPrefix: string, token?: string, append = false) => {
    if (!bucket) return;
    setLoadingObjects(true);
    try {
      const res = await api.listObjects(tab.connectionId, bucket, targetPrefix, token);
      setEntries((prev) => (append ? [...prev, ...res.entries] : res.entries));
      setTruncated(res.truncated);
      setNextToken(res.nextContinuationToken);
      setPrefix(targetPrefix);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to list objects');
    } finally {
      setLoadingObjects(false);
    }
  };

  useEffect(() => {
    setSelectedBucket('');
    setPrefix('');
    setEntries([]);
    loadBuckets(true);
  }, [tab.connectionId]);

  useEffect(() => {
    if (selectedBucket) {
      loadObjects(selectedBucket, '');
    }
  }, [selectedBucket]);

  const handleCreateBucket = async () => {
    const name = window.prompt('Create new Bucket name (globally unique, lowercase):');
    if (!name?.trim()) return;
    try {
      await api.createObjectBucket(tab.connectionId, name.trim());
      notify('success', `Bucket "${name.trim()}" created`);
      await loadBuckets();
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to create bucket');
    }
  };

  const handleCreateFolder = async () => {
    if (!selectedBucket) return;
    const name = window.prompt('New folder name:');
    if (!name?.trim()) return;
    const clean = name.trim().replace(/^\/+|\/+$/g, '');
    const key = `${prefix}${clean}/`;
    try {
      await api.saveTextObject(tab.connectionId, selectedBucket, key, '', 'application/x-directory');
      notify('success', `Created folder "${clean}/"`);
      loadObjects(selectedBucket, prefix);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to create folder');
    }
  };

  const handleUploadChange = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file || !selectedBucket) return;
    setUploading(true);
    try {
      const key = `${prefix}${file.name}`;
      await api.uploadObjectFile(tab.connectionId, selectedBucket, key, file);
      notify('success', `Uploaded "${file.name}" (${formatSize(file.size)})`);
      loadObjects(selectedBucket, prefix);
    } catch (err) {
      notify('error', err instanceof Error ? err.message : 'Upload failed');
    } finally {
      setUploading(false);
      if (fileInputRef.current) fileInputRef.current.value = '';
    }
  };

  const handleOpenEntry = async (entry: ObjectEntry) => {
    if (entry.folder) {
      loadObjects(selectedBucket, entry.key);
      return;
    }
    try {
      const res = await api.previewObject(tab.connectionId, selectedBucket, entry.key);
      setPreview(res);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Preview unavailable');
    }
  };

  const handleSavePreview = async () => {
    if (!preview || preview.kind !== 'text') return;
    setSavingPreview(true);
    try {
      await api.saveTextObject(tab.connectionId, preview.bucket, preview.key, preview.content || '');
      notify('success', `Saved "${preview.key}"`);
      loadObjects(selectedBucket, prefix);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to save object');
    } finally {
      setSavingPreview(false);
    }
  };

  const handlePresign = async (entry: ObjectEntry) => {
    try {
      const res = await api.presignObject(tab.connectionId, selectedBucket, entry.key, 900);
      setPresignModal(res);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Failed to generate presigned URL');
    }
  };

  const handleDelete = async (entry: ObjectEntry) => {
    if (!window.confirm(`Permanently delete "${entry.key}" from bucket "${selectedBucket}"?`)) return;
    try {
      await api.deleteObject(tab.connectionId, selectedBucket, entry.key);
      notify('info', `Deleted "${entry.key}"`);
      loadObjects(selectedBucket, prefix);
    } catch (e) {
      notify('error', e instanceof Error ? e.message : 'Delete failed');
    }
  };

  const breadcrumbs = prefix.split('/').filter(Boolean);

  return (
    <div className="flex flex-col h-full min-h-0" style={{ backgroundColor: 'var(--bg-surface)' }}>
      {/* Top Toolbar */}
      <div
        className="h-[40px] shrink-0 px-3 border-b flex items-center justify-between gap-2"
        style={{ backgroundColor: 'var(--bg-elevated)', borderColor: 'var(--border-subtle)' }}
      >
        <div className="flex items-center gap-2 min-w-0">
          <Cloud size={15} className="text-sky-400 shrink-0" />
          <span className="text-[12.5px] font-semibold truncate">
            {conn?.type === 'ALIYUN_OSS' ? 'Aliyun OSS' : 'Tencent COS'} · {selectedBucket || 'Select Bucket'}
          </span>
        </div>

        <div className="flex items-center gap-1.5">
          <input ref={fileInputRef} type="file" className="hidden" onChange={handleUploadChange} />
          <button
            onClick={() => fileInputRef.current?.click()}
            disabled={!selectedBucket || uploading}
            className="lh-btn lh-btn-primary !h-[26px]"
          >
            <Upload size={12} />
            {uploading ? 'Uploading...' : 'Upload File'}
          </button>
          <button onClick={handleCreateFolder} disabled={!selectedBucket} className="lh-btn lh-btn-subtle !h-[26px]">
            <FolderPlus size={12} />
            New Folder
          </button>
          <button
            onClick={() => selectedBucket && loadObjects(selectedBucket, prefix)}
            className="lh-btn !h-[26px]"
            title="Refresh Objects"
          >
            <RefreshCw size={12} className={loadingObjects ? 'animate-spin' : ''} />
          </button>
        </div>
      </div>

      {/* Main Split: Buckets Sidebar + Object Table */}
      <div className="flex-1 min-h-0 flex">
        {/* Buckets List */}
        <div
          className="w-[240px] shrink-0 border-r flex flex-col"
          style={{ backgroundColor: 'var(--bg-rail)', borderColor: 'var(--border-subtle)' }}
        >
          <div className="px-3 py-2 border-b flex items-center justify-between" style={{ borderColor: 'var(--border-subtle)' }}>
            <span className="text-[10.5px] font-semibold uppercase tracking-wider" style={{ color: 'var(--text-muted)' }}>
              Buckets ({buckets.length})
            </span>
            <div className="flex items-center gap-0.5">
              <button onClick={() => loadBuckets()} className="lh-btn !h-[22px] !px-1.5" title="Refresh Buckets">
                <RefreshCw size={11} className={loadingBuckets ? 'animate-spin' : ''} />
              </button>
              <button onClick={handleCreateBucket} className="lh-btn !h-[22px] !px-1.5" title="Create Bucket">
                <Plus size={12} />
              </button>
            </div>
          </div>

          <div className="flex-1 overflow-y-auto p-2 space-y-1">
            {buckets.map((b) => (
              <div
                key={b.name}
                onClick={() => setSelectedBucket(b.name)}
                className={`px-2.5 py-2 rounded-lg cursor-pointer transition-colors ${
                  selectedBucket === b.name ? 'bg-sky-500/15 text-sky-300 font-medium' : 'hover:bg-white/[0.04]'
                }`}
              >
                <div className="font-mono text-[12px] truncate">{b.name}</div>
                {(b.region || b.location) && (
                  <div className="font-mono text-[10px] mt-0.5 truncate" style={{ color: 'var(--text-muted)' }}>
                    {b.region || b.location}
                  </div>
                )}
              </div>
            ))}
          </div>
        </div>

        {/* Objects Explorer */}
        <div className="flex-1 min-w-0 flex flex-col">
          {/* Prefix Breadcrumb */}
          <div
            className="h-[34px] shrink-0 px-3 border-b flex items-center gap-1 font-mono text-[11.5px] overflow-x-auto"
            style={{ borderColor: 'var(--border-subtle)', color: 'var(--text-secondary)' }}
          >
            <button
              onClick={() => selectedBucket && loadObjects(selectedBucket, '')}
              className="hover:text-sky-400 cursor-pointer"
            >
              {selectedBucket || 'root'}
            </button>
            {breadcrumbs.map((part, i) => {
              const target = breadcrumbs.slice(0, i + 1).join('/') + '/';
              return (
                <span key={target} className="flex items-center gap-1">
                  <ChevronRight size={12} style={{ color: 'var(--text-muted)' }} />
                  <button
                    onClick={() => loadObjects(selectedBucket, target)}
                    className="hover:text-sky-400 cursor-pointer"
                  >
                    {part}
                  </button>
                </span>
              );
            })}
          </div>

          {/* Object Table */}
          <div className="flex-1 overflow-auto">
            <table className="w-full text-left border-collapse">
              <thead>
                <tr
                  className="sticky top-0 text-[11px] font-mono uppercase border-b"
                  style={{ backgroundColor: 'var(--bg-rail)', color: 'var(--text-muted)' }}
                >
                  <th className="py-2 px-3">Object Key</th>
                  <th className="py-2 px-3 w-[110px]">Size</th>
                  <th className="py-2 px-3 w-[115px]">Class</th>
                  <th className="py-2 px-3 w-[180px]">Last Modified</th>
                  <th className="py-2 px-3 w-[120px] text-right">Actions</th>
                </tr>
              </thead>
              <tbody>
                {entries.length === 0 ? (
                  <tr>
                    <td colSpan={5} className="py-12 text-center text-[12.5px]" style={{ color: 'var(--text-muted)' }}>
                      {loadingObjects ? 'Listing cloud objects...' : 'No objects in this prefix.'}
                    </td>
                  </tr>
                ) : (
                  entries.map((entry) => (
                    <tr
                      key={entry.key}
                      onClick={() => handleOpenEntry(entry)}
                      className="group border-b hover:bg-sky-500/[0.06] cursor-pointer transition-colors"
                      style={{ borderColor: 'var(--border-subtle)' }}
                    >
                      <td className="py-2 px-3 font-mono text-[12px] flex items-center gap-2">
                        {entry.folder ? (
                          <Folder size={14} className="text-sky-400 shrink-0" />
                        ) : (
                          <FileText size={14} style={{ color: 'var(--text-muted)' }} className="shrink-0" />
                        )}
                        <span className="truncate">{entry.name}</span>
                      </td>
                      <td className="py-2 px-3 font-mono text-[11.5px] tabular-nums" style={{ color: 'var(--text-secondary)' }}>
                        {entry.folder ? '—' : formatSize(entry.size)}
                      </td>
                      <td className="py-2 px-3">
                        <span
                          className="text-[10px] font-mono px-1.5 py-0.5 rounded"
                          style={{ backgroundColor: 'var(--bg-elevated)', color: 'var(--text-muted)' }}
                        >
                          {entry.storageClass || 'STANDARD'}
                        </span>
                      </td>
                      <td className="py-2 px-3 font-mono text-[11px] tabular-nums" style={{ color: 'var(--text-muted)' }}>
                        {entry.lastModified ? new Date(entry.lastModified).toLocaleString() : '—'}
                      </td>
                      <td
                        className="py-2 px-3 text-right"
                        onClick={(e) => e.stopPropagation()}
                      >
                        <div className="inline-flex items-center gap-1">
                          {!entry.folder && (
                            <>
                              <button
                                onClick={() => handleOpenEntry(entry)}
                                className="p-1 rounded hover:bg-sky-500/20 text-sky-400 cursor-pointer"
                                title="Preview / Edit"
                              >
                                <Eye size={13} />
                              </button>
                              <button
                                onClick={() => handlePresign(entry)}
                                className="p-1 rounded hover:bg-emerald-500/20 text-emerald-400 cursor-pointer"
                                title="Generate Pre-Signed URL"
                              >
                                <Link2 size={13} />
                              </button>
                            </>
                          )}
                          <button
                            onClick={() => handleDelete(entry)}
                            className="p-1 rounded hover:bg-red-500/20 text-red-400 cursor-pointer"
                            title="Delete"
                          >
                            <Trash2 size={13} />
                          </button>
                        </div>
                      </td>
                    </tr>
                  ))
                )}
              </tbody>
            </table>

            {truncated && nextToken && (
              <div className="p-3 text-center">
                <button
                  onClick={() => loadObjects(selectedBucket, prefix, nextToken, true)}
                  className="lh-btn lh-btn-subtle"
                >
                  Load Next Page
                </button>
              </div>
            )}
          </div>
        </div>
      </div>

      {/* Inline Preview / Monaco Editor Modal */}
      {preview && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/65 backdrop-blur-[2px] p-6">
          <div
            role="dialog"
            aria-modal="true"
            className="w-full max-w-[840px] h-[78vh] rounded-xl border flex flex-col overflow-hidden lh-elevated"
            style={{ borderColor: 'var(--border-strong)' }}
          >
            <div className="px-4 py-2.5 border-b flex items-center justify-between" style={{ borderColor: 'var(--border-subtle)' }}>
              <span className="font-mono text-[12px] font-medium truncate">
                {preview.bucket}/{preview.key}
              </span>
              <div className="flex items-center gap-2">
                {preview.kind === 'text' && (
                  <button onClick={handleSavePreview} disabled={savingPreview} className="lh-btn lh-btn-primary">
                    <Save size={12} />
                    {savingPreview ? 'Saving...' : 'Save to Cloud'}
                  </button>
                )}
                <button onClick={() => setPreview(null)} className="lh-btn !px-1.5">
                  <X size={14} />
                </button>
              </div>
            </div>
            <div className="flex-1 min-h-0 overflow-auto">
              {preview.kind === 'image' && preview.base64 ? (
                <div className="h-full flex items-center justify-center p-6">
                  <img
                    src={`data:${preview.mimeType || 'image/png'};base64,${preview.base64}`}
                    alt={preview.key}
                    className="max-w-full max-h-full rounded-lg border"
                    style={{ borderColor: 'var(--border-subtle)' }}
                  />
                </div>
              ) : (
                <Editor
                  height="100%"
                  theme={theme === 'dark' ? 'vs-dark' : 'vs'}
                  value={preview.content || ''}
                  onChange={(v) => setPreview({ ...preview, content: v ?? '' })}
                  options={{ fontFamily: "'JetBrains Mono', monospace", fontSize: 13, minimap: { enabled: false } }}
                />
              )}
            </div>
          </div>
        </div>
      )}

      {/* Pre-Signed URL Modal */}
      {presignModal && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 backdrop-blur-[2px] p-4">
          <div
            role="dialog"
            aria-modal="true"
            className="w-full max-w-[540px] rounded-xl border overflow-hidden lh-elevated"
            style={{ borderColor: 'var(--border-strong)' }}
          >
            <div className="px-4 py-3 border-b flex items-center justify-between" style={{ borderColor: 'var(--border-subtle)' }}>
              <span className="text-[13px] font-semibold flex items-center gap-2">
                <Link2 size={14} className="text-emerald-400" />
                Pre-Signed Temporary Download Link
              </span>
              <button onClick={() => setPresignModal(null)} className="lh-btn !px-1.5">
                <X size={14} />
              </button>
            </div>
            <div className="p-4 space-y-3">
              <div className="text-[11.5px]" style={{ color: 'var(--text-muted)' }}>
                Valid for <strong>{Math.round(presignModal.expiresInSeconds / 60)} minutes</strong> · {presignModal.bucket}/{presignModal.key}
              </div>
              <textarea readOnly rows={4} value={presignModal.url} className="lh-textarea font-mono text-[11px]" />
              <div className="flex justify-end gap-2">
                <button
                  onClick={async () => {
                    await navigator.clipboard.writeText(presignModal.url);
                    setCopiedUrl(true);
                    setTimeout(() => setCopiedUrl(false), 1500);
                  }}
                  className="lh-btn lh-btn-primary"
                >
                  {copiedUrl ? <Check size={12} /> : <Copy size={12} />}
                  {copiedUrl ? 'Copied Link' : 'Copy Presigned URL'}
                </button>
              </div>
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
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}
