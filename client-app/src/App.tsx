import {
  Shield,
  MessageSquare,
  FileText,
  Upload,
  LogOut,
  ShieldCheck,
} from "lucide-react";
import { useCallback, useEffect, useState } from "react";
import { getDocuments, getMe, loginWithPassword } from "./api";
import { AdminIngestView } from "./components/AdminIngestView";
import { ChatView } from "./components/ChatView";
import { DocumentsView } from "./components/DocumentsView";
import { GovernanceView } from "./components/GovernanceView";
import { LoginPanel } from "./components/LoginPanel";
import type { DocumentItem, UserProfile } from "./types";

type Tab = "chat" | "documents" | "admin" | "governance";

export function App() {
  const [token, setToken] = useState<string | null>(() => sessionStorage.getItem("rag_jwt"));
  const [profile, setProfile] = useState<UserProfile | null>(null);
  const [documents, setDocuments] = useState<DocumentItem[]>([]);
  const [authLoading, setAuthLoading] = useState(false);
  const [authError, setAuthError] = useState<string | null>(null);
  const [docsLoading, setDocsLoading] = useState(false);
  const [tab, setTab] = useState<Tab>("chat");

  const refreshUserState = useCallback(async (jwt: string) => {
    setDocsLoading(true);
    try {
      const [me, docs] = await Promise.all([getMe(jwt), getDocuments(jwt)]);
      setProfile(me);
      setDocuments(docs);
    } catch {
      sessionStorage.removeItem("rag_jwt");
      setToken(null);
      setProfile(null);
      setDocuments([]);
    } finally {
      setDocsLoading(false);
    }
  }, []);

  useEffect(() => {
    if (token) {
      refreshUserState(token);
    }
  }, [token, refreshUserState]);

  const handleLogin = async (username: string, password: string) => {
    setAuthLoading(true);
    setAuthError(null);
    try {
      const jwt = await loginWithPassword(username, password);
      sessionStorage.setItem("rag_jwt", jwt);
      setToken(jwt);
      setTab("chat");
    } catch (err) {
      setAuthError(err instanceof Error ? err.message : "Authentication failed");
    } finally {
      setAuthLoading(false);
    }
  };

  const handleLogout = () => {
    sessionStorage.removeItem("rag_jwt");
    setToken(null);
    setProfile(null);
    setDocuments([]);
  };

  if (!token || !profile) {
    return <LoginPanel onLogin={handleLogin} loading={authLoading} error={authError} />;
  }

  const isAdmin = profile.roles.includes("ROLE_ADMIN");

  return (
    <div className="min-h-screen bg-slate-950 text-slate-100 flex flex-col">
      {/* Top Navbar */}
      <header className="border-b border-slate-800 bg-slate-900/90 backdrop-blur-xs sticky top-0 z-30">
        <div className="max-w-7xl mx-auto px-4 py-3 flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-3">
            <div className="w-8 h-8 rounded-xl bg-indigo-600/20 border border-indigo-500/40 flex items-center justify-center text-indigo-300">
              <Shield className="w-4 h-4" />
            </div>
            <div>
              <div className="text-sm font-bold text-slate-100 leading-tight">AegisRAG</div>
              <div className="text-[11px] text-slate-400">ReBAC-Secured Enterprise Search</div>
            </div>
          </div>

          {/* Nav Tabs */}
          <nav className="flex items-center gap-1.5 bg-slate-950 border border-slate-800 p-1 rounded-xl text-xs">
            <button
              onClick={() => setTab("chat")}
              className={`px-3 py-1.5 rounded-lg flex items-center gap-1.5 cursor-pointer transition ${
                tab === "chat" ? "bg-indigo-600 text-white font-semibold" : "text-slate-400 hover:text-slate-200"
              }`}
            >
              <MessageSquare className="w-3.5 h-3.5" />
              RAG Chat
            </button>
            <button
              onClick={() => setTab("documents")}
              className={`px-3 py-1.5 rounded-lg flex items-center gap-1.5 cursor-pointer transition ${
                tab === "documents" ? "bg-indigo-600 text-white font-semibold" : "text-slate-400 hover:text-slate-200"
              }`}
            >
              <FileText className="w-3.5 h-3.5" />
              Documents ({profile.authorizedDocumentCount})
            </button>
            <button
              onClick={() => setTab("admin")}
              className={`px-3 py-1.5 rounded-lg flex items-center gap-1.5 cursor-pointer transition ${
                tab === "admin" ? "bg-indigo-600 text-white font-semibold" : "text-slate-400 hover:text-slate-200"
              }`}
            >
              <Upload className="w-3.5 h-3.5" />
              Admin Upload
            </button>
            <button
              onClick={() => setTab("governance")}
              className={`px-3 py-1.5 rounded-lg flex items-center gap-1.5 cursor-pointer transition ${
                tab === "governance" ? "bg-indigo-600 text-white font-semibold" : "text-slate-400 hover:text-slate-200"
              }`}
            >
              <ShieldCheck className="w-3.5 h-3.5" />
              Audit & Governance
            </button>
          </nav>

          {/* Active User & Logout */}
          <div className="flex items-center gap-3">
            <div className="text-right">
              <div className="text-xs font-semibold text-slate-100 flex items-center gap-1.5 justify-end">
                <span>{profile.username}</span>
                <span
                  className={`px-1.5 py-0.5 rounded text-[10px] font-semibold ${
                    isAdmin
                      ? "bg-amber-500/15 text-amber-300 border border-amber-500/30"
                      : "bg-slate-800 text-slate-300 border border-slate-700"
                  }`}
                >
                  {isAdmin ? "ADMIN" : "USER"}
                </span>
              </div>
              <div className="text-[11px] text-slate-400">{profile.email || profile.userId}</div>
            </div>
            <button
              onClick={handleLogout}
              className="px-3 py-1.5 rounded-xl bg-slate-950 hover:bg-slate-800 border border-slate-800 text-xs text-slate-300 flex items-center gap-1.5 cursor-pointer"
              title="Switch user"
            >
              <LogOut className="w-3.5 h-3.5" />
              Switch User
            </button>
          </div>
        </div>
      </header>

      {/* Main Content */}
      <main className="flex-1 max-w-7xl w-full mx-auto px-4 py-4">
        {tab === "chat" && (
          <ChatView token={token} authorizedCount={profile.authorizedDocumentCount} />
        )}
        {tab === "documents" && (
          <DocumentsView
            token={token}
            isAdmin={isAdmin}
            documents={documents}
            loading={docsLoading}
            onRefresh={() => refreshUserState(token)}
          />
        )}
        {tab === "admin" && (
          <AdminIngestView
            token={token}
            isAdmin={isAdmin}
            onIngested={() => refreshUserState(token)}
          />
        )}
        {tab === "governance" && (
          <GovernanceView
            token={token}
            isAdmin={isAdmin}
            onChanged={() => refreshUserState(token)}
          />
        )}
      </main>
    </div>
  );
}

export default App;
