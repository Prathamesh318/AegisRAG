import {
  X,
  ShieldPlus,
  ShieldMinus,
  CheckCircle2,
  AlertCircle,
  Loader2,
  Trash2,
  GitBranch,
  FolderOpen,
} from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import {
  explainDocumentAccess,
  getDocumentPermissions,
  grantPermission,
  revokePermission,
  setDocumentFolder,
} from "../api";
import type { DocumentExplainResponse, DocumentItem, PermissionEntry } from "../types";

interface PermissionsModalProps {
  token: string;
  doc: DocumentItem;
  onClose: () => void;
  onChanged: () => void;
}

const RELATIONS = ["viewer", "editor", "owner", "commenter", "blocked"];

export function PermissionsModal({ token, doc, onClose, onChanged }: PermissionsModalProps) {
  const [subjectType, setSubjectType] = useState<"user" | "group">("user");
  const [subjectId, setSubjectId] = useState("bob");
  const [relation, setRelation] = useState("viewer");
  const [busy, setBusy] = useState(false);
  const [loadingList, setLoadingList] = useState(true);
  const [entries, setEntries] = useState<PermissionEntry[]>([]);
  const [status, setStatus] = useState<{ ok: boolean; text: string } | null>(null);

  const [explainUser, setExplainUser] = useState("bob");
  const [explaining, setExplaining] = useState(false);
  const [explainData, setExplainData] = useState<DocumentExplainResponse | null>(null);
  const [folderId, setFolderId] = useState("engineering-docs");

  const loadPermissions = useCallback(async () => {
    setLoadingList(true);
    try {
      const data = await getDocumentPermissions(token, doc.documentId);
      setEntries(data.permissions || []);
    } catch {
      setEntries([]);
    } finally {
      setLoadingList(false);
    }
  }, [token, doc.documentId]);

  useEffect(() => {
    loadPermissions();
  }, [loadPermissions]);

  const handleExplain = async () => {
    setExplaining(true);
    try {
      const res = await explainDocumentAccess(token, doc.documentId, explainUser);
      setExplainData(res);
    } catch (err) {
      setStatus({
        ok: false,
        text: err instanceof Error ? err.message : "Explain failed",
      });
    } finally {
      setExplaining(false);
    }
  };

  const handleFolderAssign = async (action: "attach" | "detach") => {
    if (!folderId.trim()) return;
    setBusy(true);
    setStatus(null);
    try {
      await setDocumentFolder(token, doc.documentId, folderId.trim(), action);
      setStatus({
        ok: true,
        text:
          action === "attach"
            ? `Attached folder:${folderId.trim()} as parent_folder`
            : `Detached folder:${folderId.trim()}`,
      });
      await loadPermissions();
      onChanged();
    } catch (err) {
      setStatus({
        ok: false,
        text: err instanceof Error ? err.message : "Folder update failed",
      });
    } finally {
      setBusy(false);
    }
  };

  const handleAction = async (mode: "grant" | "revoke") => {
    if (!subjectId.trim()) return;
    setBusy(true);
    setStatus(null);
    try {
      if (mode === "grant") {
        await grantPermission(token, doc.documentId, subjectType, subjectId.trim(), relation);
        setStatus({
          ok: true,
          text: `Granted ${subjectType}:${subjectId.trim()}#${relation} on ${doc.documentId}`,
        });
      } else {
        await revokePermission(token, doc.documentId, subjectType, subjectId.trim(), relation);
        setStatus({
          ok: true,
          text: `Revoked ${subjectType}:${subjectId.trim()}#${relation} from ${doc.documentId}`,
        });
      }
      await loadPermissions();
      onChanged();
    } catch (err) {
      setStatus({
        ok: false,
        text: err instanceof Error ? err.message : "Operation failed",
      });
    } finally {
      setBusy(false);
    }
  };

  const handleQuickRevoke = async (entry: PermissionEntry) => {
    if (entry.subjectType !== "user" && entry.subjectType !== "group") return;
    setBusy(true);
    setStatus(null);
    try {
      await revokePermission(
        token,
        doc.documentId,
        entry.subjectType,
        entry.subjectId,
        entry.relation
      );
      setStatus({
        ok: true,
        text: `Revoked ${entry.subjectType}:${entry.subjectId}#${entry.relation}`,
      });
      await loadPermissions();
      onChanged();
    } catch (err) {
      setStatus({
        ok: false,
        text: err instanceof Error ? err.message : "Failed to revoke permission",
      });
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 bg-black/70 backdrop-blur-xs flex items-center justify-center p-4">
      <div className="w-full max-w-xl max-h-[90vh] overflow-y-auto bg-slate-900 border border-slate-800 rounded-2xl p-6 space-y-5 shadow-2xl">
        <div className="flex items-start justify-between gap-3">
          <div className="min-w-0">
            <h3 className="text-base font-semibold text-slate-100 truncate">Manage ReBAC Permissions</h3>
            <p className="text-xs text-slate-400 truncate mt-0.5">
              {doc.title} (<code className="font-mono text-slate-300">{doc.documentId}</code>)
            </p>
          </div>
          <button
            onClick={onClose}
            className="p-1.5 rounded-lg text-slate-400 hover:text-slate-200 hover:bg-slate-800 cursor-pointer"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        {/* Live OpenFGA Tuple List */}
        <div className="space-y-2">
          <div className="text-xs font-semibold text-slate-300">
            Active OpenFGA Tuples ({entries.length})
          </div>
          <div className="max-h-40 overflow-y-auto space-y-1.5 rounded-xl bg-slate-950 border border-slate-800 p-2.5">
            {loadingList ? (
              <div className="flex items-center justify-center gap-2 py-4 text-xs text-slate-400">
                <Loader2 className="w-4 h-4 animate-spin" /> Loading OpenFGA tuples...
              </div>
            ) : entries.length === 0 ? (
              <div className="text-xs text-slate-500 text-center py-3">
                No direct tuples on this document (access may be via folder inheritance).
              </div>
            ) : (
              entries.map((e, i) => (
                <div
                  key={`${e.subjectType}-${e.subjectId}-${e.relation}-${i}`}
                  className="flex items-center justify-between gap-2 px-2.5 py-1.5 rounded-lg bg-slate-900 border border-slate-800 text-xs"
                >
                  <div className="flex items-center gap-2 min-w-0">
                    <span className="font-mono text-slate-200 truncate">
                      {e.subjectType}:{e.subjectId}
                    </span>
                    <span
                      className={`px-2 py-0.5 rounded text-[11px] font-semibold ${
                        e.relation === "blocked"
                          ? "bg-rose-500/15 text-rose-300 border border-rose-500/30"
                          : "bg-indigo-500/15 text-indigo-300 border border-indigo-500/30"
                      }`}
                    >
                      {e.relation}
                    </span>
                  </div>
                  {(e.subjectType === "user" || e.subjectType === "group") && (
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() => handleQuickRevoke(e)}
                      className="p-1 rounded text-slate-400 hover:text-rose-400 cursor-pointer disabled:opacity-40"
                      title="Revoke tuple"
                    >
                      <Trash2 className="w-3.5 h-3.5" />
                    </button>
                  )}
                </div>
              ))
            )}
          </div>
        </div>

        {/* Add / Revoke Form */}
        <div className="space-y-3 border-t border-slate-800 pt-4">
          <div className="grid grid-cols-2 gap-3">
            <div>
              <label className="block text-xs font-medium text-slate-300 mb-1">Subject Type</label>
              <select
                value={subjectType}
                onChange={(e) => {
                  const next = e.target.value as "user" | "group";
                  setSubjectType(next);
                  setSubjectId(next === "group" ? "engineering" : "bob");
                }}
                className="w-full px-3 py-2 rounded-xl bg-slate-950 border border-slate-800 text-xs text-slate-100"
              >
                <option value="user">user</option>
                <option value="group">group</option>
              </select>
            </div>
            <div>
              <label className="block text-xs font-medium text-slate-300 mb-1">Relation</label>
              <select
                value={relation}
                onChange={(e) => setRelation(e.target.value)}
                className="w-full px-3 py-2 rounded-xl bg-slate-950 border border-slate-800 text-xs text-slate-100"
              >
                {RELATIONS.map((r) => (
                  <option key={r} value={r}>
                    {r}
                  </option>
                ))}
              </select>
            </div>
          </div>

          <div>
            <label className="block text-xs font-medium text-slate-300 mb-1">
              {subjectType === "user" ? "Username (e.g. alice, bob, carol, dave, eve)" : "Group ID (e.g. engineering, finance, exec)"}
            </label>
            <input
              type="text"
              value={subjectId}
              onChange={(e) => setSubjectId(e.target.value)}
              className="w-full px-3 py-2 rounded-xl bg-slate-950 border border-slate-800 text-xs text-slate-100"
              placeholder={subjectType === "user" ? "bob" : "engineering"}
            />
          </div>

          {status && (
            <div
              className={`p-3 rounded-xl border text-xs flex items-start gap-2 ${
                status.ok
                  ? "bg-emerald-500/10 border-emerald-500/30 text-emerald-300"
                  : "bg-rose-500/10 border-rose-500/30 text-rose-300"
              }`}
            >
              {status.ok ? <CheckCircle2 className="w-4 h-4 shrink-0 mt-0.5" /> : <AlertCircle className="w-4 h-4 shrink-0 mt-0.5" />}
              <span>{status.text}</span>
            </div>
          )}

          <div className="grid grid-cols-2 gap-3 pt-1">
            <button
              type="button"
              disabled={busy}
              onClick={() => handleAction("grant")}
              className="py-2.5 px-3 rounded-xl bg-emerald-600 hover:bg-emerald-500 disabled:opacity-50 text-white text-xs font-semibold flex items-center justify-center gap-1.5 cursor-pointer"
            >
              <ShieldPlus className="w-4 h-4" />
              Grant
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={() => handleAction("revoke")}
              className="py-2.5 px-3 rounded-xl bg-rose-600 hover:bg-rose-500 disabled:opacity-50 text-white text-xs font-semibold flex items-center justify-center gap-1.5 cursor-pointer"
            >
              <ShieldMinus className="w-4 h-4" />
              Revoke
            </button>
          </div>
        </div>

        {/* Parent Folder Inheritance */}
        <div className="space-y-2 border-t border-slate-800 pt-4">
          <div className="flex items-center gap-1.5 text-xs font-semibold text-slate-300">
            <FolderOpen className="w-4 h-4 text-amber-400" />
            Parent Folder Inheritance (parent_folder)
          </div>
          <div className="flex gap-2 text-xs">
            <input
              type="text"
              value={folderId}
              onChange={(e) => setFolderId(e.target.value)}
              placeholder="engineering-docs, finance-docs, api-specs"
              className="flex-1 px-3 py-2 rounded-xl bg-slate-950 border border-slate-800 text-slate-100"
            />
            <button
              type="button"
              disabled={busy}
              onClick={() => handleFolderAssign("attach")}
              className="px-3 py-2 rounded-xl bg-indigo-600 hover:bg-indigo-500 text-white font-semibold cursor-pointer"
            >
              Attach
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={() => handleFolderAssign("detach")}
              className="px-3 py-2 rounded-xl bg-slate-800 hover:bg-slate-700 text-slate-200 font-semibold cursor-pointer"
            >
              Detach
            </button>
          </div>
        </div>

        {/* OpenFGA Explain Access */}
        <div className="space-y-3 border-t border-slate-800 pt-4">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-1.5 text-xs font-semibold text-slate-300">
              <GitBranch className="w-4 h-4 text-indigo-400" />
              Explain Access (OpenFGA Expand & Check)
            </div>
          </div>

          <div className="flex gap-2">
            <input
              type="text"
              value={explainUser}
              onChange={(e) => setExplainUser(e.target.value)}
              placeholder="User ID (e.g. eve, bob, dave)"
              className="flex-1 px-3 py-2 rounded-xl bg-slate-950 border border-slate-800 text-xs text-slate-100"
            />
            <button
              type="button"
              disabled={explaining}
              onClick={handleExplain}
              className="px-3.5 py-2 rounded-xl bg-indigo-600 hover:bg-indigo-500 disabled:opacity-50 text-white text-xs font-semibold cursor-pointer"
            >
              {explaining ? "Checking..." : "Explain"}
            </button>
          </div>

          {explainData && (
            <div className="space-y-2 rounded-xl bg-slate-950 border border-slate-800 p-3 text-xs">
              {explainData.userEvaluation && (
                <div className="space-y-2">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="font-mono text-slate-200">user:{explainData.userEvaluation.userId}</span>
                    <span
                      className={`px-2 py-0.5 rounded font-semibold ${
                        explainData.userEvaluation.canView
                          ? "bg-emerald-500/15 text-emerald-300 border border-emerald-500/30"
                          : "bg-rose-500/15 text-rose-300 border border-rose-500/30"
                      }`}
                    >
                      can_view: {explainData.userEvaluation.canView ? "ALLOW" : "DENY"}
                    </span>
                    {explainData.userEvaluation.canEdit && (
                      <span className="px-2 py-0.5 rounded bg-indigo-500/15 text-indigo-300 border border-indigo-500/30">
                        can_edit
                      </span>
                    )}
                    {explainData.userEvaluation.owner && (
                      <span className="px-2 py-0.5 rounded bg-amber-500/15 text-amber-300 border border-amber-500/30">
                        owner
                      </span>
                    )}
                    {explainData.userEvaluation.blocked && (
                      <span className="px-2 py-0.5 rounded bg-rose-500/20 text-rose-300 border border-rose-500/40">
                        BLOCKED
                      </span>
                    )}
                  </div>
                  <div className="text-[11px] text-slate-400">
                    Groups:{" "}
                    {explainData.userEvaluation.memberOfGroups.length > 0
                      ? explainData.userEvaluation.memberOfGroups.map((g) => `group:${g}`).join(", ")
                      : "none"}
                  </div>
                </div>
              )}

              <div>
                <div className="text-[11px] font-semibold text-slate-400 mb-1">
                  OpenFGA Expand Tree (can_view)
                </div>
                <pre className="max-h-40 overflow-auto p-2 rounded-lg bg-slate-900 border border-slate-800 text-[11px] text-slate-300 font-mono">
                  {JSON.stringify(explainData.expandTree, null, 2)}
                </pre>
              </div>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
