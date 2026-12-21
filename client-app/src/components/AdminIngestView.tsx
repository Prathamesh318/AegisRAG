import {
  Upload,
  FilePlus2,
  Shield,
  CheckCircle2,
  AlertCircle,
  Loader2,
} from "lucide-react";
import { useState } from "react";
import {
  getIngestionStatus,
  ingestInlineDocument,
  uploadDocument,
} from "../api";
import type { DocumentItem, IngestStatusResponse } from "../types";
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

  const pollStatus = async (documentId: string, fallbackTitle: string) => {
    for (let i = 0; i < 30; i++) {
      await new Promise((r) => setTimeout(r, 1200));
      try {
        const s = await getIngestionStatus(token, documentId);
        setTracked(s);
        if (s.status === "INDEXED" || s.status === "ERROR") {
          onIngested();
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
    <div className="grid grid-cols-1 lg:grid-cols-12 gap-4">
      <div className="lg:col-span-7 bg-slate-900 border border-slate-800 rounded-2xl p-5 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="text-base font-semibold text-slate-100">Ingest New Document</h2>
            <p className="text-xs text-slate-400">
              Publishes to RabbitMQ (<code className="font-mono">ingestion.documents</code>) and indexes chunks into Milvus, Elasticsearch, and Neo4j.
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
