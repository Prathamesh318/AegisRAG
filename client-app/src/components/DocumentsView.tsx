import {
  FileText,
  RefreshCw,
  Search,
  Shield,
  Lock,
  CheckCircle2,
  AlertCircle,
  Trash2,
  Eye,
} from "lucide-react";
import { useState } from "react";
import { ApiError, deleteDocument, getDocumentById } from "../api";
import type { DocumentItem } from "../types";
import { DocumentPreviewModal } from "./DocumentPreviewModal";
import { PermissionsModal } from "./PermissionsModal";

interface DocumentsViewProps {
  token: string;
  isAdmin: boolean;
  documents: DocumentItem[];
  loading: boolean;
  onRefresh: () => void;
}

export function DocumentsView({ token, isAdmin, documents, loading, onRefresh }: DocumentsViewProps) {
  const [search, setSearch] = useState("");
  const [managingDoc, setManagingDoc] = useState<DocumentItem | null>(null);
  const [previewDoc, setPreviewDoc] = useState<DocumentItem | null>(null);
  const [deletingId, setDeletingId] = useState<string | null>(null);
  const [deleteMsg, setDeleteMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [probeId, setProbeId] = useState("budget-2026");
  const [probeResult, setProbeResult] = useState<{ ok: boolean; msg: string } | null>(null);

  const handleDelete = async (doc: DocumentItem) => {
    setDeletingId(doc.documentId);
    setDeleteMsg(null);
    try {
      const res = await deleteDocument(token, doc.documentId);
      setDeleteMsg({
        ok: true,
        text: `Deleted "${doc.title}" (${res.tuplesDeleted} OpenFGA tuple(s) purged)`,
      });
      onRefresh();
    } catch (err) {
      setDeleteMsg({
        ok: false,
        text: err instanceof Error ? err.message : "Delete failed",
      });
    } finally {
      setDeletingId(null);
    }
  };

  const filtered = documents.filter(
    (d) =>
      d.title.toLowerCase().includes(search.toLowerCase()) ||
      d.documentId.toLowerCase().includes(search.toLowerCase())
  );

  const handleProbe = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!probeId.trim()) return;
    setProbeResult(null);
    try {
      const doc = await getDocumentById(token, probeId.trim());
      setProbeResult({
        ok: true,
        msg: `200 OK — Allowed to view "${doc.title}" (${doc.ingestionStatus}, ${doc.chunkCount} chunks)`,
      });
    } catch (err) {
      if (err instanceof ApiError) {
        setProbeResult({
          ok: false,
          msg:
            err.status === 403
              ? `403 Forbidden — OpenFGA denied access to "${probeId.trim()}" for your user`
              : `HTTP ${err.status}: ${err.message}`,
        });
      } else {
        setProbeResult({ ok: false, msg: "Probe failed" });
      }
    }
  };

  return (
    <div className="space-y-4">
      {/* Header + Search */}
      <div className="bg-slate-900 border border-slate-800 rounded-2xl p-4 flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-base font-semibold text-slate-100">
            Authorized Documents ({documents.length})
          </h2>
          <p className="text-xs text-slate-400">
            Filtered live by OpenFGA <code className="font-mono text-slate-300">can_view</code> relationships for your credentials.
          </p>
        </div>

        <div className="flex items-center gap-2 w-full sm:w-auto">
          <div className="relative flex-1 sm:w-64">
            <Search className="w-4 h-4 text-slate-400 absolute left-3 top-1/2 -translate-y-1/2" />
            <input
              type="text"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              placeholder="Filter by title or ID..."
              className="w-full pl-9 pr-3 py-2 rounded-xl bg-slate-950 border border-slate-800 text-xs text-slate-100 focus:outline-none focus:border-indigo-500"
            />
          </div>
          <button
            onClick={onRefresh}
            disabled={loading}
            className="px-3 py-2 rounded-xl bg-slate-950 hover:bg-slate-800 border border-slate-800 text-xs text-slate-200 flex items-center gap-1.5 cursor-pointer"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${loading ? "animate-spin" : ""}`} />
            Refresh
          </button>
        </div>
      </div>

      {/* Delete feedback */}
      {deleteMsg && (
        <div
          className={`p-3 rounded-xl border text-xs flex items-center gap-2 ${
            deleteMsg.ok
              ? "bg-emerald-500/10 border-emerald-500/30 text-emerald-300"
              : "bg-rose-500/10 border-rose-500/30 text-rose-300"
          }`}
        >
          {deleteMsg.ok ? <CheckCircle2 className="w-4 h-4 shrink-0" /> : <AlertCircle className="w-4 h-4 shrink-0" />}
          <span>{deleteMsg.text}</span>
        </div>
      )}

      {/* Document Cards */}
      {filtered.length === 0 ? (
        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-10 text-center text-sm text-slate-400">
          No authorized documents match your filter.
        </div>
      ) : (
        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-3">
          {filtered.map((doc) => (
            <div
              key={doc.documentId}
              className="bg-slate-900 border border-slate-800 rounded-2xl p-4 flex flex-col justify-between gap-3"
            >
              <div className="space-y-2">
                <div className="flex items-start justify-between gap-2">
                  <div className="flex items-center gap-2 min-w-0">
                    <FileText className="w-4 h-4 text-indigo-400 shrink-0" />
                    <h3 className="text-sm font-semibold text-slate-100 truncate">{doc.title}</h3>
                  </div>
                  <span
                    className={`px-2 py-0.5 rounded-md text-[11px] font-semibold shrink-0 ${
                      doc.ingestionStatus === "INDEXED"
                        ? "bg-emerald-500/15 text-emerald-300 border border-emerald-500/30"
                        : doc.ingestionStatus === "ERROR"
                        ? "bg-rose-500/15 text-rose-300 border border-rose-500/30"
                        : "bg-amber-500/15 text-amber-300 border border-amber-500/30"
                    }`}
                  >
                    {doc.ingestionStatus}
                  </span>
                </div>

                <div className="text-xs font-mono text-slate-400 truncate">{doc.documentId}</div>

                <div className="flex flex-wrap gap-2 text-[11px] text-slate-400">
                  <span className="px-2 py-0.5 rounded bg-slate-950 border border-slate-800">
                    {doc.chunkCount} chunk(s)
                  </span>
                  {doc.mimeType && (
                    <span className="px-2 py-0.5 rounded bg-slate-950 border border-slate-800 truncate max-w-[170px]">
                      {doc.mimeType}
                    </span>
                  )}
                </div>
              </div>

              <div className="flex items-center gap-2">
                <button
                  onClick={() => setPreviewDoc(doc)}
                  className="py-2 px-3 rounded-xl bg-slate-950 hover:bg-slate-800 border border-slate-800 hover:border-emerald-500/40 text-xs font-medium text-emerald-300 flex items-center justify-center gap-1.5 cursor-pointer transition"
                  title="Preview or download authorized content"
                >
                  <Eye className="w-3.5 h-3.5" />
                  Preview
                </button>
                <button
                  onClick={() => setManagingDoc(doc)}
                  className="flex-1 py-2 px-3 rounded-xl bg-slate-950 hover:bg-slate-800 border border-slate-800 hover:border-indigo-500/40 text-xs font-medium text-slate-200 flex items-center justify-center gap-1.5 cursor-pointer transition"
                >
                  <Shield className="w-3.5 h-3.5 text-indigo-400" />
                  Permissions
                </button>
                {isAdmin && (
                  <button
                    onClick={() => handleDelete(doc)}
                    disabled={deletingId === doc.documentId}
                    className="py-2 px-3 rounded-xl bg-slate-950 hover:bg-rose-500/15 border border-slate-800 hover:border-rose-500/40 text-xs font-medium text-rose-300 flex items-center justify-center cursor-pointer disabled:opacity-40 transition"
                    title="Delete & purge document (Admin)"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                  </button>
                )}
              </div>
            </div>
          ))}
        </div>
      )}

      {/* Direct Access Check Probe */}
      <div className="bg-slate-900 border border-slate-800 rounded-2xl p-4 space-y-3">
        <div className="flex items-center gap-2 text-xs font-semibold text-slate-200">
          <Lock className="w-4 h-4 text-amber-400" />
          Test Direct Document Access (<code className="font-mono text-slate-300">GET /api/v1/documents/&#123;id&#125;</code>)
        </div>
        <form onSubmit={handleProbe} className="flex flex-wrap items-center gap-2">
          <input
            type="text"
            value={probeId}
            onChange={(e) => setProbeId(e.target.value)}
            placeholder="e.g. budget-2026 or quarterly-report"
            className="flex-1 min-w-[220px] px-3 py-2 rounded-xl bg-slate-950 border border-slate-800 text-xs text-slate-100 font-mono"
          />
          <button
            type="submit"
            className="px-4 py-2 rounded-xl bg-slate-800 hover:bg-slate-700 text-xs font-semibold text-slate-100 cursor-pointer"
          >
            Check Access
          </button>
        </form>

        {probeResult && (
          <div
            className={`p-3 rounded-xl border text-xs flex items-center gap-2 ${
              probeResult.ok
                ? "bg-emerald-500/10 border-emerald-500/30 text-emerald-300"
                : "bg-rose-500/10 border-rose-500/30 text-rose-300"
            }`}
          >
            {probeResult.ok ? <CheckCircle2 className="w-4 h-4 shrink-0" /> : <AlertCircle className="w-4 h-4 shrink-0" />}
            <span>{probeResult.msg}</span>
          </div>
        )}
      </div>

      {managingDoc && (
        <PermissionsModal
          token={token}
          doc={managingDoc}
          onClose={() => setManagingDoc(null)}
          onChanged={onRefresh}
        />
      )}

      {previewDoc && (
        <DocumentPreviewModal
          token={token}
          documentId={previewDoc.documentId}
          fallbackTitle={previewDoc.title}
          onClose={() => setPreviewDoc(null)}
        />
      )}
    </div>
  );
}
