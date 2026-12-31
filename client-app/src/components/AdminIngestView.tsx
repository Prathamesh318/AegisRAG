import {
  Upload,
  FilePlus2,
  Shield,
  CheckCircle2,
  AlertCircle,
  Loader2,
  RefreshCw,
  RotateCcw,
  Trash2,
  AlertTriangle,
} from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import {
  getFailedIngestions,
  getIngestionStatus,
  ingestInlineDocument,
  purgeDlq,
  replayAllDlq,
  retryFailedDocument,
  uploadDocument,
} from "../api";
import type {
  DocumentItem,
  FailedIngestionsResponse,
  IngestStatusResponse,
} from "../types";
import { PermissionsModal } from "./PermissionsModal";

interface AdminIngestViewProps {
  token: string;
  isAdmin: boolean;
  onIngested: () => void;
}

export function AdminIngestView({ token, isAdmin, onIngested }: AdminIngestViewProps) {
  const [mode, setMode] = useState<"file" | "text">("file");
  const [file, setFile] = useState<File | null>(null);
  const [title, setTitle] = useState("");
  const [inlineContent, setInlineContent] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [tracked, setTracked] = useState<IngestStatusResponse | null>(null);
  const [shareDoc, setShareDoc] = useState<DocumentItem | null>(null);

  const [dlqData, setDlqData] = useState<FailedIngestionsResponse | null>(null);
  const [dlqBusy, setDlqBusy] = useState(false);
  const [dlqNotice, setDlqNotice] = useState<string | null>(null);

  const loadDlq = useCallback(async () => {
    if (!isAdmin) return;
    try {
      const res = await getFailedIngestions(token);
      setDlqData(res);
    } catch {
      // ignore initial DLQ poll errors
    }
  }, [token, isAdmin]);

  useEffect(() => {
    loadDlq();
  }, [loadDlq]);

  const pollStatus = async (documentId: string, fallbackTitle: string) => {
    for (let i = 0; i < 30; i++) {
      await new Promise((r) => setTimeout(r, 1200));
      try {
        const s = await getIngestionStatus(token, documentId);
        setTracked(s);
        if (s.status === "INDEXED" || s.status === "ERROR") {
          onIngested();
          loadDlq();
          return;
        }
      } catch {
        break;
      }
    }
    setTracked((prev) => prev || { documentId, title: fallbackTitle, status: "PENDING" });
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    setSubmitting(true);

    try {
      let res: IngestStatusResponse;
      if (mode === "file") {
        if (!file) throw new Error("Please select a file (.txt, .md, .pdf, .docx, .json, .csv)");
        res = await uploadDocument(token, file, title);
      } else {
        if (!title.trim() || !inlineContent.trim()) {
          throw new Error("Please enter both a title and document content");
        }
        res = await ingestInlineDocument(token, title.trim(), inlineContent.trim());
      }
      setTracked(res);
      setFile(null);
      setInlineContent("");
      await pollStatus(res.documentId, res.title || title);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Upload failed");
    } finally {
      setSubmitting(false);
    }
  };

  const handleRetryDoc = async (documentId: string, docTitle: string) => {
    setDlqBusy(true);
    setDlqNotice(null);
    try {
      await retryFailedDocument(token, documentId);
      setDlqNotice(`Re-queued "${docTitle}" for ingestion.`);
      setTracked({ documentId, title: docTitle, status: "PENDING" });
      await pollStatus(documentId, docTitle);
    } catch (err) {
      setDlqNotice(err instanceof Error ? err.message : "Retry failed");
    } finally {
      setDlqBusy(false);
    }
  };

  const handleReplayAll = async () => {
    setDlqBusy(true);
    setDlqNotice(null);
    try {
      const res = await replayAllDlq(token);
      setDlqNotice(`Replayed ${res.replayedCount} message(s) from DLQ (remaining: ${res.remainingDlqCount}).`);
      await loadDlq();
      onIngested();
    } catch (err) {
      setDlqNotice(err instanceof Error ? err.message : "Replay failed");
    } finally {
      setDlqBusy(false);
    }
  };

  const handlePurgeDlq = async () => {
    setDlqBusy(true);
    setDlqNotice(null);
    try {
      const res = await purgeDlq(token);
      setDlqNotice(`Purged ${res.purgedCount} message(s) from ${res.dlqQueue}.`);
      await loadDlq();
    } catch (err) {
      setDlqNotice(err instanceof Error ? err.message : "Purge failed");
    } finally {
      setDlqBusy(false);
    }
  };

  if (!isAdmin) {
    return (
      <div className="bg-slate-900 border border-slate-800 rounded-2xl p-8 text-center space-y-2">
        <AlertCircle className="w-8 h-8 text-amber-400 mx-auto" />
        <h2 className="text-base font-semibold text-slate-100">Admin Role Required</h2>
        <p className="text-xs text-slate-400 max-w-md mx-auto">
          Your current user does not have <code className="font-mono text-slate-200">ROLE_ADMIN</code>. Sign in as{" "}
          <strong className="text-slate-200">alice</strong> to upload or ingest new documents.
        </p>
      </div>
    );
  }

  return (
    <div className="space-y-4">
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-4">
        <div className="lg:col-span-7 bg-slate-900 border border-slate-800 rounded-2xl p-5 space-y-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 className="text-base font-semibold text-slate-100">Ingest New Document</h2>
              <p className="text-xs text-slate-400">
                Stores files in MinIO, publishes to RabbitMQ (<code className="font-mono">ingestion.documents</code>), and indexes chunks into Milvus, Elasticsearch, and Neo4j.
              </p>
            </div>
            <div className="flex rounded-xl bg-slate-950 border border-slate-800 p-1 text-xs">
              <button
                type="button"
                onClick={() => setMode("file")}
                className={`px-3 py-1 rounded-lg cursor-pointer ${
                  mode === "file" ? "bg-indigo-600 text-white font-semibold" : "text-slate-400"
                }`}
              >
                Upload File
              </button>
              <button
                type="button"
                onClick={() => setMode("text")}
                className={`px-3 py-1 rounded-lg cursor-pointer ${
                  mode === "text" ? "bg-indigo-600 text-white font-semibold" : "text-slate-400"
                }`}
              >
                Paste Text
              </button>
            </div>
          </div>

          <form onSubmit={handleSubmit} className="space-y-4">
            <div>
              <label className="block text-xs font-medium text-slate-300 mb-1">
                Document Title {mode === "file" && "(optional — defaults to filename)"}
              </label>
              <input
                type="text"
                value={title}
                onChange={(e) => setTitle(e.target.value)}
                placeholder="e.g. Q1 Security Policy"
                className="w-full px-3.5 py-2.5 rounded-xl bg-slate-950 border border-slate-800 text-sm text-slate-100 focus:outline-none focus:border-indigo-500"
              />
            </div>

            {mode === "file" ? (
              <div>
                <label className="block text-xs font-medium text-slate-300 mb-1">
                  Select File (.txt, .md, .pdf, .docx, .json, .csv)
                </label>
                <label className="flex flex-col items-center justify-center p-6 rounded-xl border-2 border-dashed border-slate-700 hover:border-indigo-500 bg-slate-950 cursor-pointer transition">
                  <Upload className="w-6 h-6 text-indigo-400 mb-2" />
                  <span className="text-xs text-slate-300 font-medium">
                    {file ? `${file.name} (${(file.size / 1024).toFixed(1)} KB)` : "Click to choose a file"}
                  </span>
                  <input
                    type="file"
                    accept=".txt,.md,.pdf,.docx,.json,.csv,.html,.yaml,.yml"
                    onChange={(e) => setFile(e.target.files?.[0] || null)}
                    className="hidden"
                  />
                </label>
              </div>
            ) : (
              <div>
                <label className="block text-xs font-medium text-slate-300 mb-1">Document Text</label>
                <textarea
                  rows={7}
                  value={inlineContent}
                  onChange={(e) => setInlineContent(e.target.value)}
                  placeholder="Paste document paragraphs here..."
                  className="w-full px-3.5 py-2.5 rounded-xl bg-slate-950 border border-slate-800 text-xs text-slate-100 focus:outline-none focus:border-indigo-500"
                />
              </div>
            )}

            {error && (
              <div className="flex items-start gap-2 p-3 rounded-xl bg-rose-500/10 border border-rose-500/30 text-rose-300 text-xs">
                <AlertCircle className="w-4 h-4 shrink-0 mt-0.5" />
                <span>{error}</span>
              </div>
            )}

            <button
              type="submit"
              disabled={submitting}
              className="w-full py-2.5 px-4 rounded-xl bg-indigo-600 hover:bg-indigo-500 disabled:opacity-50 text-white text-sm font-semibold flex items-center justify-center gap-2 cursor-pointer"
            >
              <FilePlus2 className="w-4 h-4" />
              {submitting ? "Uploading & Indexing..." : "Upload & Index Document"}
            </button>
          </form>
        </div>

        {/* Live Status Panel */}
        <div className="lg:col-span-5 bg-slate-900 border border-slate-800 rounded-2xl p-5 space-y-4">
          <h3 className="text-base font-semibold text-slate-100">Ingestion Status</h3>
          {!tracked ? (
            <div className="text-xs text-slate-400 py-8 text-center">
              Upload a document to watch its status transition from <code className="font-mono">PENDING</code> →{" "}
              <code className="font-mono">INDEXED</code> and immediately grant user/group access.
            </div>
          ) : (
            <div className="space-y-4">
              <div className="p-4 rounded-xl bg-slate-950 border border-slate-800 space-y-2 text-xs">
                <div className="flex items-center justify-between gap-2">
                  <span className="font-semibold text-slate-100 truncate">{tracked.title || tracked.documentId}</span>
                  <span
                    className={`px-2 py-0.5 rounded-md font-semibold inline-flex items-center gap-1 ${
                      tracked.status === "INDEXED"
                        ? "bg-emerald-500/15 text-emerald-300 border border-emerald-500/30"
                        : tracked.status === "ERROR"
                        ? "bg-rose-500/15 text-rose-300 border border-rose-500/30"
                        : "bg-amber-500/15 text-amber-300 border border-amber-500/30"
                    }`}
                  >
                    {tracked.status === "PENDING" && <Loader2 className="w-3 h-3 animate-spin" />}
                    {tracked.status === "INDEXED" && <CheckCircle2 className="w-3 h-3" />}
                    {tracked.status}
                  </span>
                </div>
                <div className="font-mono text-slate-400 break-all">ID: {tracked.documentId}</div>
                {tracked.chunkCount !== undefined && (
                  <div className="text-slate-300">Indexed chunks: {tracked.chunkCount}</div>
                )}
                {tracked.errorMessage && (
                  <div className="text-rose-300 font-mono text-[11px] break-words">
                    Error: {tracked.errorMessage}
                  </div>
                )}
              </div>

              <button
                type="button"
                onClick={() =>
                  setShareDoc({
                    documentId: tracked.documentId,
                    title: tracked.title || tracked.documentId,
                    ingestionStatus: tracked.status,
                    chunkCount: Number(tracked.chunkCount || 0),
                  })
                }
                className="w-full py-2.5 px-4 rounded-xl bg-emerald-600 hover:bg-emerald-500 text-white text-xs font-semibold flex items-center justify-center gap-2 cursor-pointer"
              >
                <Shield className="w-4 h-4" />
                Grant Permissions on This Document
              </button>
            </div>
          )}
        </div>
      </div>

      {/* Failed Ingestions & RabbitMQ DLQ */}
      <section className="bg-slate-900 border border-slate-800 rounded-2xl p-5 space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <AlertTriangle className="w-4 h-4 text-amber-400" />
            <h3 className="text-sm font-semibold text-slate-100">
              Failed Ingestions &amp; Dead-Letter Queue (<code className="font-mono text-xs">{dlqData?.dlqQueue || "ingestion.documents.dlq"}</code>)
            </h3>
            <span className="px-2 py-0.5 rounded-md bg-slate-950 border border-slate-800 text-[11px] font-mono text-amber-300">
              DLQ: {dlqData?.dlqMessageCount ?? 0} msg(s)
            </span>
          </div>

          <div className="flex items-center gap-2 text-xs">
            <button
              type="button"
              disabled={dlqBusy}
              onClick={loadDlq}
              className="px-3 py-1.5 rounded-xl bg-slate-950 hover:bg-slate-800 border border-slate-800 text-slate-200 flex items-center gap-1.5 cursor-pointer"
            >
              <RefreshCw className="w-3.5 h-3.5" />
              Refresh
            </button>
            <button
              type="button"
              disabled={dlqBusy || !dlqData?.dlqMessageCount}
              onClick={handleReplayAll}
              className="px-3 py-1.5 rounded-xl bg-indigo-600 hover:bg-indigo-500 disabled:opacity-40 text-white font-semibold flex items-center gap-1.5 cursor-pointer"
            >
              <RotateCcw className="w-3.5 h-3.5" />
              Replay All DLQ
            </button>
            <button
              type="button"
              disabled={dlqBusy || !dlqData?.dlqMessageCount}
              onClick={handlePurgeDlq}
              className="px-3 py-1.5 rounded-xl bg-rose-600/80 hover:bg-rose-600 disabled:opacity-40 text-white font-semibold flex items-center gap-1.5 cursor-pointer"
            >
              <Trash2 className="w-3.5 h-3.5" />
              Purge DLQ
            </button>
          </div>
        </div>

        {dlqNotice && (
          <div className="px-3 py-2 rounded-xl bg-slate-950 border border-slate-800 text-xs text-slate-300">
            {dlqNotice}
          </div>
        )}

        {!dlqData || dlqData.failedDocuments.length === 0 ? (
          <div className="text-xs text-slate-500 py-4 text-center">
            No failed document ingestions recorded.
          </div>
        ) : (
          <div className="space-y-2">
            {dlqData.failedDocuments.map((fd) => (
              <div
                key={fd.documentId}
                className="p-3 rounded-xl bg-slate-950 border border-rose-500/20 flex flex-wrap items-center justify-between gap-3 text-xs"
              >
                <div className="space-y-1 min-w-0 flex-1">
                  <div className="flex items-center gap-2">
                    <span className="font-semibold text-slate-100 truncate">{fd.title}</span>
                    <span className="font-mono text-[11px] text-slate-500">{fd.documentId}</span>
                    <span className="px-1.5 py-0.5 rounded bg-rose-500/15 text-rose-300 border border-rose-500/30 text-[10px]">
                      retries: {fd.retryCount}
                    </span>
                  </div>
                  {fd.lastError && (
                    <div className="font-mono text-[11px] text-rose-300 break-words">{fd.lastError}</div>
                  )}
                </div>

                <button
                  type="button"
                  disabled={dlqBusy}
                  onClick={() => handleRetryDoc(fd.documentId, fd.title)}
                  className="px-3 py-1.5 rounded-xl bg-indigo-600 hover:bg-indigo-500 disabled:opacity-50 text-white font-semibold flex items-center gap-1.5 cursor-pointer shrink-0"
                >
                  <RotateCcw className="w-3.5 h-3.5" />
                  Retry
                </button>
              </div>
            ))}
          </div>
        )}
      </section>

      {shareDoc && (
        <PermissionsModal
          token={token}
          doc={shareDoc}
          onClose={() => setShareDoc(null)}
          onChanged={onIngested}
        />
      )}
    </div>
  );
}
