import {
  Activity,
  Users,
  ShieldCheck,
  RefreshCw,
  Plus,
  Trash2,
  AlertCircle,
  BarChart3,
  FolderTree,
} from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import {
  addGroupMember,
  getAnalytics,
  getAuditEvents,
  getFolders,
  getGroups,
  removeGroupMember,
  updateFolderPermission,
} from "../api";
import type { AnalyticsSummary, AuditEventItem, FolderItem, GroupItem } from "../types";

interface GovernanceViewProps {
  token: string;
  isAdmin: boolean;
  onChanged: () => void;
}

const EVENT_TYPES = [
  "",
  "AUTH_CHECK",
  "QUERY",
  "PERMISSION_GRANT",
  "PERMISSION_REVOKE",
  "INGESTION",
  "ADMIN_ACTION",
  "USER_LOGIN",
];

export function GovernanceView({ token, isAdmin, onChanged }: GovernanceViewProps) {
  const [analytics, setAnalytics] = useState<AnalyticsSummary | null>(null);
  const [groups, setGroups] = useState<GroupItem[]>([]);
  const [folders, setFolders] = useState<FolderItem[]>([]);
  const [auditEvents, setAuditEvents] = useState<AuditEventItem[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const [eventTypeFilter, setEventTypeFilter] = useState("");
  const [decisionFilter, setDecisionFilter] = useState("");
  const [actorFilter, setActorFilter] = useState("");

  const [selectedGroup, setSelectedGroup] = useState("engineering");
  const [memberType, setMemberType] = useState<"user" | "group">("user");
  const [memberId, setMemberId] = useState("");

  const [selectedFolder, setSelectedFolder] = useState("finance-docs");
  const [folderSubjType, setFolderSubjType] = useState<"user" | "group" | "folder">("group");
  const [folderSubjId, setFolderSubjId] = useState("");
  const [folderRel, setFolderRel] = useState("viewer");

  const loadAll = useCallback(async () => {
    if (!isAdmin) return;
    setLoading(true);
    setError(null);
    try {
      const [stats, groupList, folderList, audits] = await Promise.all([
        getAnalytics(token),
        getGroups(token),
        getFolders(token),
        getAuditEvents(token, {
          eventType: eventTypeFilter || undefined,
          decision: decisionFilter || undefined,
          actorId: actorFilter || undefined,
          limit: 80,
        }),
      ]);
      setAnalytics(stats);
      setGroups(groupList);
      setFolders(folderList);
      setAuditEvents(audits);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to load governance data");
    } finally {
      setLoading(false);
    }
  }, [token, isAdmin, eventTypeFilter, decisionFilter, actorFilter]);

  useEffect(() => {
    loadAll();
  }, [loadAll]);

  const handleAddMember = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!memberId.trim()) return;
    setError(null);
    try {
      await addGroupMember(token, selectedGroup, memberId.trim(), memberType);
      setMemberId("");
      await loadAll();
      onChanged();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to add group member");
    }
  };

  const handleRemoveMember = async (groupId: string, subjType: string, subjId: string) => {
    setError(null);
    try {
      await removeGroupMember(
        token,
        groupId,
        subjId,
        subjType === "group" ? "group" : "user"
      );
      await loadAll();
      onChanged();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to remove group member");
    }
  };

  const handleFolderGrant = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!folderSubjId.trim()) return;
    setError(null);
    try {
      await updateFolderPermission(
        token,
        selectedFolder,
        folderSubjType,
        folderSubjId.trim(),
        folderRel,
        "grant"
      );
      setFolderSubjId("");
      await loadAll();
      onChanged();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to grant folder permission");
    }
  };

  const handleFolderRevoke = async (
    folderId: string,
    subjType: string,
    subjId: string,
    rel: string
  ) => {
    setError(null);
    try {
      const mapped: "user" | "group" | "folder" =
        subjType === "group" ? "group" : subjType === "folder" ? "folder" : "user";
      await updateFolderPermission(token, folderId, mapped, subjId, rel, "revoke");
      await loadAll();
      onChanged();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to revoke folder permission");
    }
  };

  if (!isAdmin) {
    return (
      <div className="bg-slate-900 border border-slate-800 rounded-2xl p-8 text-center space-y-2">
        <AlertCircle className="w-8 h-8 text-amber-400 mx-auto" />
        <h2 className="text-base font-semibold text-slate-100">Admin Role Required</h2>
        <p className="text-xs text-slate-400 max-w-md mx-auto">
          Sign in as an administrator (<strong className="text-slate-200">alice</strong>) to view compliance audit logs, analytics, and manage ReBAC group memberships.
        </p>
      </div>
    );
  }

  return (
    <div className="space-y-4">
      {error && (
        <div className="p-3 rounded-xl bg-rose-500/10 border border-rose-500/30 text-rose-300 text-xs flex items-center gap-2">
          <AlertCircle className="w-4 h-4 shrink-0" />
          <span>{error}</span>
        </div>
      )}

      {/* Analytics Overview */}
      <div className="bg-slate-900 border border-slate-800 rounded-2xl p-4 space-y-3">
        <div className="flex items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <BarChart3 className="w-4 h-4 text-indigo-400" />
            <h2 className="text-sm font-semibold text-slate-100">System Analytics & Quality</h2>
          </div>
          <button
            type="button"
            onClick={loadAll}
            disabled={loading}
            className="px-3 py-1.5 rounded-xl bg-slate-950 hover:bg-slate-800 border border-slate-800 text-xs text-slate-200 flex items-center gap-1.5 cursor-pointer"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${loading ? "animate-spin" : ""}`} />
            Refresh
          </button>
        </div>

        {analytics && (
          <div className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-6 gap-3 text-xs">
            <StatCard label="Documents" value={`${analytics.indexedDocuments}/${analytics.totalDocuments} indexed`} />
            <StatCard label="Indexed Chunks" value={String(analytics.totalChunks)} />
            <StatCard label="Total Queries" value={String(analytics.totalQueries)} />
            <StatCard label="P95 Latency" value={`${analytics.p95LatencyMs} ms`} />
            <StatCard
              label="Avg Groundedness"
              value={`${Math.round(analytics.avgGroundedness * 100)}%`}
            />
            <StatCard
              label="User Feedback"
              value={`+${analytics.positiveFeedback} / -${analytics.negativeFeedback}`}
            />
          </div>
        )}
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-12 gap-4">
        {/* Group Management */}
        <section className="lg:col-span-5 bg-slate-900 border border-slate-800 rounded-2xl p-4 space-y-3">
          <div className="flex items-center gap-2">
            <Users className="w-4 h-4 text-indigo-400" />
            <h3 className="text-sm font-semibold text-slate-100">ReBAC Groups & Memberships</h3>
          </div>

          <form onSubmit={handleAddMember} className="grid grid-cols-12 gap-2 text-xs">
            <select
              value={selectedGroup}
              onChange={(e) => setSelectedGroup(e.target.value)}
              className="col-span-4 px-2.5 py-2 rounded-xl bg-slate-950 border border-slate-800 text-slate-100"
            >
              {groups.map((g) => (
                <option key={g.groupId} value={g.groupId}>
                  {g.groupId}
                </option>
              ))}
            </select>
            <select
              value={memberType}
              onChange={(e) => setMemberType(e.target.value as "user" | "group")}
              className="col-span-3 px-2 py-2 rounded-xl bg-slate-950 border border-slate-800 text-slate-100"
            >
              <option value="user">user</option>
              <option value="group">group</option>
            </select>
            <input
              type="text"
              value={memberId}
              onChange={(e) => setMemberId(e.target.value)}
              placeholder="e.g. bob"
              className="col-span-3 px-2.5 py-2 rounded-xl bg-slate-950 border border-slate-800 text-slate-100"
            />
            <button
              type="submit"
              className="col-span-2 px-2 py-2 rounded-xl bg-indigo-600 hover:bg-indigo-500 text-white font-semibold flex items-center justify-center cursor-pointer"
              title="Add member"
            >
              <Plus className="w-4 h-4" />
            </button>
          </form>

          <div className="space-y-2 max-h-[420px] overflow-y-auto pr-1">
            {groups.map((g) => (
              <div
                key={g.groupId}
                className="p-3 rounded-xl bg-slate-950 border border-slate-800 space-y-2"
              >
                <div className="flex items-center justify-between text-xs">
                  <span className="font-mono font-semibold text-indigo-300">group:{g.groupId}</span>
                  <span className="text-[11px] text-slate-500">{g.members.length} tuple(s)</span>
                </div>
                <div className="flex flex-wrap gap-1.5">
                  {g.members.length === 0 ? (
                    <span className="text-[11px] text-slate-500">No members in OpenFGA</span>
                  ) : (
                    g.members.map((m, idx) => (
                      <span
                        key={`${g.groupId}-${m.subjectType}-${m.subjectId}-${idx}`}
                        className="inline-flex items-center gap-1 px-2 py-0.5 rounded-lg bg-slate-900 border border-slate-800 text-[11px] text-slate-200 font-mono"
                      >
                        {m.subjectType}:{m.subjectId} ({m.relation})
                        <button
                          type="button"
                          onClick={() => handleRemoveMember(g.groupId, m.subjectType, m.subjectId)}
                          className="text-slate-500 hover:text-rose-400 cursor-pointer"
                          title="Remove member"
                        >
                          <Trash2 className="w-3 h-3" />
                        </button>
                      </span>
                    ))
                  )}
                </div>
              </div>
            ))}
          </div>
        </section>

        {/* Compliance Audit Trail */}
        <section className="lg:col-span-7 bg-slate-900 border border-slate-800 rounded-2xl p-4 space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-2">
              <ShieldCheck className="w-4 h-4 text-emerald-400" />
              <h3 className="text-sm font-semibold text-slate-100">Immutable Audit Trail</h3>
            </div>
            <div className="flex flex-wrap items-center gap-2 text-xs">
              <select
                value={eventTypeFilter}
                onChange={(e) => setEventTypeFilter(e.target.value)}
                className="px-2 py-1 rounded-lg bg-slate-950 border border-slate-800 text-slate-200"
              >
                {EVENT_TYPES.map((t) => (
                  <option key={t || "ALL"} value={t}>
                    {t || "All Event Types"}
                  </option>
                ))}
              </select>
              <select
                value={decisionFilter}
                onChange={(e) => setDecisionFilter(e.target.value)}
                className="px-2 py-1 rounded-lg bg-slate-950 border border-slate-800 text-slate-200"
              >
                <option value="">All Decisions</option>
                <option value="ALLOW">ALLOW</option>
                <option value="DENY">DENY</option>
              </select>
              <input
                type="text"
                value={actorFilter}
                onChange={(e) => setActorFilter(e.target.value)}
                placeholder="Filter actor..."
                className="w-28 px-2 py-1 rounded-lg bg-slate-950 border border-slate-800 text-slate-200"
              />
            </div>
          </div>

          <div className="max-h-[460px] overflow-auto rounded-xl border border-slate-800 bg-slate-950">
            <table className="w-full text-left text-xs">
              <thead className="bg-slate-900 text-[11px] uppercase text-slate-400 sticky top-0">
                <tr>
                  <th className="px-3 py-2">Time</th>
                  <th className="px-3 py-2">Type</th>
                  <th className="px-3 py-2">Actor</th>
                  <th className="px-3 py-2">Action / Resource</th>
                  <th className="px-3 py-2">Decision</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/70">
                {auditEvents.length === 0 ? (
                  <tr>
                    <td colSpan={5} className="px-3 py-8 text-center text-slate-500">
                      <Activity className="w-5 h-5 mx-auto mb-1 opacity-50" />
                      No matching audit events.
                    </td>
                  </tr>
                ) : (
                  auditEvents.map((ev) => (
                    <tr key={ev.eventId} className="hover:bg-slate-900/60">
                      <td className="px-3 py-2 font-mono text-[11px] text-slate-400 whitespace-nowrap">
                        {new Date(ev.timestamp).toLocaleTimeString()}
                      </td>
                      <td className="px-3 py-2 font-mono text-[11px] text-indigo-300">
                        {ev.eventType}
                      </td>
                      <td className="px-3 py-2 font-mono text-slate-200">{ev.actorId}</td>
                      <td className="px-3 py-2 text-slate-300">
                        <div className="font-mono text-[11px]">{ev.action}</div>
                        {ev.resourceId && (
                          <div className="text-[11px] text-slate-500 truncate max-w-[200px]">
                            {ev.resourceType}:{ev.resourceId}
                          </div>
                        )}
                      </td>
                      <td className="px-3 py-2">
                        {ev.decision ? (
                          <span
                            className={`px-2 py-0.5 rounded text-[10px] font-semibold ${
                              ev.decision === "ALLOW"
                                ? "bg-emerald-500/15 text-emerald-300 border border-emerald-500/30"
                                : "bg-rose-500/15 text-rose-300 border border-rose-500/30"
                            }`}
                          >
                            {ev.decision}
                          </span>
                        ) : (
                          <span className="text-slate-600">—</span>
                        )}
                      </td>
                    </tr>
                  ))
                )}
              </tbody>
            </table>
          </div>
        </section>
      </div>

      {/* Folders & Inheritance (OpenFGA) */}
      <section className="bg-slate-900 border border-slate-800 rounded-2xl p-4 space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <FolderTree className="w-4 h-4 text-amber-400" />
            <h3 className="text-sm font-semibold text-slate-100">
              Folder Hierarchy & Inherited Permissions (OpenFGA)
            </h3>
          </div>

          <form onSubmit={handleFolderGrant} className="flex flex-wrap items-center gap-2 text-xs">
            <select
              value={selectedFolder}
              onChange={(e) => setSelectedFolder(e.target.value)}
              className="px-2.5 py-1.5 rounded-xl bg-slate-950 border border-slate-800 text-slate-100"
            >
              {folders.map((f) => (
                <option key={f.folderId} value={f.folderId}>
                  folder:{f.folderId}
                </option>
              ))}
            </select>
            <select
              value={folderSubjType}
              onChange={(e) => setFolderSubjType(e.target.value as "user" | "group" | "folder")}
              className="px-2 py-1.5 rounded-xl bg-slate-950 border border-slate-800 text-slate-100"
            >
              <option value="group">group</option>
              <option value="user">user</option>
              <option value="folder">folder</option>
            </select>
            <input
              type="text"
              value={folderSubjId}
              onChange={(e) => setFolderSubjId(e.target.value)}
              placeholder="e.g. bob or engineering"
              className="w-36 px-2.5 py-1.5 rounded-xl bg-slate-950 border border-slate-800 text-slate-100"
            />
            <select
              value={folderRel}
              onChange={(e) => setFolderRel(e.target.value)}
              className="px-2 py-1.5 rounded-xl bg-slate-950 border border-slate-800 text-slate-100"
            >
              <option value="viewer">viewer</option>
              <option value="editor">editor</option>
              <option value="owner">owner</option>
              <option value="parent">parent</option>
            </select>
            <button
              type="submit"
              className="px-3 py-1.5 rounded-xl bg-indigo-600 hover:bg-indigo-500 text-white font-semibold cursor-pointer"
            >
              Grant Folder Access
            </button>
          </form>
        </div>

        <div className="grid grid-cols-1 md:grid-cols-3 gap-3">
          {folders.map((f) => (
            <div
              key={f.folderId}
              className="p-3 rounded-xl bg-slate-950 border border-slate-800 space-y-2 text-xs"
            >
              <div className="flex items-center justify-between">
                <span className="font-mono font-semibold text-amber-300">folder:{f.folderId}</span>
                <span className="text-[11px] text-slate-500">{f.documents.length} child doc(s)</span>
              </div>

              <div className="flex flex-wrap gap-1.5">
                {f.permissions.map((p, idx) => (
                  <span
                    key={`${f.folderId}-${idx}`}
                    className="inline-flex items-center gap-1 px-2 py-0.5 rounded-lg bg-slate-900 border border-slate-800 text-[11px] font-mono text-slate-200"
                  >
                    {p.subjectType}:{p.subjectId} ({p.relation})
                    <button
                      type="button"
                      onClick={() =>
                        handleFolderRevoke(f.folderId, p.subjectType, p.subjectId, p.relation)
                      }
                      className="text-slate-500 hover:text-rose-400 cursor-pointer"
                      title="Revoke folder permission"
                    >
                      <Trash2 className="w-3 h-3" />
                    </button>
                  </span>
                ))}
              </div>

              {f.documents.length > 0 && (
                <div className="pt-1 border-t border-slate-800/70 text-[11px] text-slate-400 space-y-0.5">
                  <div className="text-slate-500">Inheriting documents:</div>
                  {f.documents.map((d) => (
                    <div key={d.documentId} className="truncate font-mono text-slate-300">
                      • {d.title} ({d.documentId})
                    </div>
                  ))}
                </div>
              )}
            </div>
          ))}
        </div>
      </section>
    </div>
  );
}

function StatCard({ label, value }: { label: string; value: string }) {
  return (
    <div className="p-3 rounded-xl bg-slate-950 border border-slate-800 space-y-1">
      <div className="text-[11px] text-slate-400">{label}</div>
      <div className="text-sm font-semibold font-mono text-slate-100">{value}</div>
    </div>
  );
}
