import { Shield, KeyRound, UserCheck, AlertCircle } from "lucide-react";
import { useState } from "react";

interface LoginPanelProps {
  onLogin: (username: string, password: string) => Promise<void>;
  loading: boolean;
  error: string | null;
}

const DEMO_USERS = [
  { username: "alice", password: "alice123", role: "ADMIN", dept: "Engineering", note: "Can upload docs & manage permissions" },
  { username: "bob", password: "bob123", role: "USER", dept: "Engineering", note: "Engineering group + quarterly-report viewer" },
  { username: "charlie", password: "charlie123", role: "USER", dept: "Finance", note: "Views budget-2026 via finance folder" },
  { username: "dave", password: "dave123", role: "USER", dept: "Finance", note: "Blocked from budget-2026 despite finance group" },
  { username: "eve", password: "eve123", role: "USER", dept: "Executive", note: "Inherits finance docs via exec → finance" },
];

export function LoginPanel({ onLogin, loading, error }: LoginPanelProps) {
  const [username, setUsername] = useState("alice");
  const [password, setPassword] = useState("alice123");

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    await onLogin(username.trim(), password);
  };

  return (
    <div className="min-h-screen flex items-center justify-center p-4 bg-slate-950">
      <div className="w-full max-w-4xl grid grid-cols-1 md:grid-cols-2 gap-6 items-stretch">
        {/* Login Form */}
        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 sm:p-8 flex flex-col justify-between space-y-6">
          <div className="space-y-3">
            <div className="inline-flex items-center gap-2 px-3 py-1 rounded-full bg-indigo-500/15 border border-indigo-500/30 text-indigo-300 text-xs font-medium">
              <Shield className="w-3.5 h-3.5" />
              Keycloak OAuth2 · OpenFGA ReBAC
            </div>
            <h1 className="text-2xl font-bold text-slate-100">AegisRAG Client</h1>
            <p className="text-sm text-slate-400">
              Sign in with Keycloak credentials. Every document listing and RAG retrieval is filtered by your relationship permissions.
            </p>
          </div>

          <form onSubmit={handleSubmit} className="space-y-4">
            <div>
              <label className="block text-xs font-medium text-slate-300 mb-1.5">Username</label>
              <input
                type="text"
                value={username}
                onChange={(e) => setUsername(e.target.value)}
                required
                className="w-full px-3.5 py-2.5 rounded-xl bg-slate-950 border border-slate-800 text-sm text-slate-100 focus:outline-none focus:border-indigo-500"
                placeholder="alice"
              />
            </div>

            <div>
              <label className="block text-xs font-medium text-slate-300 mb-1.5">Password</label>
              <input
                type="password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                required
                className="w-full px-3.5 py-2.5 rounded-xl bg-slate-950 border border-slate-800 text-sm text-slate-100 focus:outline-none focus:border-indigo-500"
                placeholder="••••••••"
              />
            </div>

            {error && (
              <div className="flex items-start gap-2 p-3 rounded-xl bg-rose-500/10 border border-rose-500/30 text-rose-300 text-xs">
                <AlertCircle className="w-4 h-4 shrink-0 mt-0.5" />
                <span>{error}</span>
              </div>
            )}

            <button
              type="submit"
              disabled={loading}
              className="w-full py-2.5 px-4 rounded-xl bg-indigo-600 hover:bg-indigo-500 disabled:opacity-50 text-white text-sm font-semibold flex items-center justify-center gap-2 transition cursor-pointer"
            >
              <KeyRound className="w-4 h-4" />
              {loading ? "Signing in..." : "Sign in with Keycloak"}
            </button>
          </form>
        </div>

        {/* One-click Demo Personas */}
        <div className="bg-slate-900 border border-slate-800 rounded-2xl p-6 sm:p-8 space-y-4">
          <div className="space-y-1">
            <h2 className="text-base font-semibold text-slate-100 flex items-center gap-2">
              <UserCheck className="w-4 h-4 text-emerald-400" />
              Quick Demo Personas
            </h2>
            <p className="text-xs text-slate-400">
              Click any seeded user to sign in immediately and compare what documents and answers they can access.
            </p>
          </div>

          <div className="space-y-2.5">
            {DEMO_USERS.map((u) => (
              <button
                key={u.username}
                type="button"
                disabled={loading}
                onClick={() => onLogin(u.username, u.password)}
                className="w-full text-left p-3 rounded-xl bg-slate-950 hover:bg-slate-800/70 border border-slate-800 hover:border-indigo-500/50 transition cursor-pointer disabled:opacity-50"
              >
                <div className="flex items-center justify-between gap-2">
                  <div className="flex items-center gap-2">
                    <span className="font-semibold text-sm text-slate-100">{u.username}</span>
                    <span className="text-xs text-slate-400">· {u.dept}</span>
                  </div>
                  <span
                    className={`px-2 py-0.5 rounded-md text-[11px] font-semibold ${
                      u.role === "ADMIN"
                        ? "bg-amber-500/15 text-amber-300 border border-amber-500/30"
                        : "bg-slate-800 text-slate-300 border border-slate-700"
                    }`}
                  >
                    {u.role}
                  </span>
                </div>
                <p className="text-xs text-slate-400 mt-1">{u.note}</p>
              </button>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}
