import {
  Send,
  Plus,
  MessageSquare,
  Trash2,
  BookOpen,
  Sparkles,
  Clock,
  AlertCircle,
  ThumbsUp,
  ThumbsDown,
  ShieldAlert,
  Radio,
} from "lucide-react";
import { useEffect, useState } from "react";
import {
  createSession,
  deleteSession,
  getSessionHistory,
  listSessions,
  mapRawCitations,
  sendQuery,
  streamQuery,
  submitQueryFeedback,
} from "../api";
import type { Citation, RetrievalStrategy, SessionItem } from "../types";
import { DocumentPreviewModal } from "./DocumentPreviewModal";

interface ChatMessage {
  id: string;
  role: "user" | "assistant";
  text: string;
  streaming?: boolean;
  citations?: Citation[];
  latencyMs?: number;
  traceId?: string;
  strategy?: string;
  rewrittenQuery?: string;
  groundedness?: number;
  guardrailIssues?: string[];
  userRating?: 1 | -1;
}

interface ChatViewProps {
  token: string;
  authorizedCount: number;
}

const SAMPLE_PROMPTS = [
  "What databases does the system architecture use?",
  "What is the FY 2026 corporate budget total and R&D allocation?",
  "What is the corporate expense policy for travel and cloud purchases?",
];

export function ChatView({ token, authorizedCount }: ChatViewProps) {
  const [sessions, setSessions] = useState<SessionItem[]>([]);
  const [activeSessionId, setActiveSessionId] = useState<string | null>(null);
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [input, setInput] = useState("");
  const [strategy, setStrategy] = useState<RetrievalStrategy>("auto");
  const [maxSources, setMaxSources] = useState(5);
  const [useStreaming, setUseStreaming] = useState(true);
  const [previewCitation, setPreviewCitation] = useState<{ documentId: string; title: string } | null>(null);
  const [sending, setSending] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const loadSessions = async () => {
    try {
      const list = await listSessions(token);
      setSessions(list);
    } catch {
      // ignore initial load errors
    }
  };

  useEffect(() => {
    setSessions([]);
    setActiveSessionId(null);
    setMessages([]);
    loadSessions();
  }, [token]);

  const selectSession = async (sessionId: string) => {
    setActiveSessionId(sessionId);
    setError(null);
    try {
      const history = await getSessionHistory(token, sessionId);
      const restored: ChatMessage[] = [];
      for (const item of history) {
        let groundedness: number | undefined;
        let userRating: 1 | -1 | undefined;
        if (item.evalScores) {
          try {
            const parsed = JSON.parse(item.evalScores);
            if (typeof parsed.groundedness_score === "number") {
              groundedness = parsed.groundedness_score;
            }
            if (parsed.user_rating === 1 || parsed.user_rating === -1) {
              userRating = parsed.user_rating;
            }
          } catch {
            // ignore malformed JSON
          }
        }

        restored.push({
          id: `${item.traceId}-q`,
          role: "user",
          text: item.originalQuery,
        });
        restored.push({
          id: `${item.traceId}-a`,
          role: "assistant",
          text: item.llmResponse || "",
          latencyMs: item.latencyMs,
          traceId: item.traceId,
          strategy: item.retrievalStrategy,
          groundedness,
          userRating,
        });
      }
      setMessages(restored);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to load session history");
    }
  };

  const handleNewSession = async () => {
    setError(null);
    try {
      const created = await createSession(token);
      setSessions((prev) => [created, ...prev]);
      setActiveSessionId(created.sessionId);
      setMessages([]);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to create session");
    }
  };

  const handleDeleteSession = async (sessionId: string) => {
    try {
      await deleteSession(token, sessionId);
      setSessions((prev) => prev.filter((s) => s.sessionId !== sessionId));
      if (activeSessionId === sessionId) {
        setActiveSessionId(null);
        setMessages([]);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to close session");
    }
  };

  const handleFeedback = async (traceId: string, rating: 1 | -1) => {
    try {
      await submitQueryFeedback(token, traceId, rating);
      setMessages((prev) =>
        prev.map((m) => (m.traceId === traceId ? { ...m, userRating: rating } : m))
      );
    } catch (err) {
      setError(err instanceof Error ? err.message : "Failed to save feedback");
    }
  };

  const submitQuery = async (question: string) => {
    const trimmed = question.trim();
    if (!trimmed || sending) return;

    setSending(true);
    setError(null);
    setInput("");

    let sessionId = activeSessionId;
    try {
      if (!sessionId) {
        const created = await createSession(token);
        sessionId = created.sessionId;
        setActiveSessionId(sessionId);
        setSessions((prev) => [created, ...prev]);
      }

      const userMsg: ChatMessage = {
        id: `u-${Date.now()}`,
        role: "user",
        text: trimmed,
      };

      if (useStreaming) {
        const tempBotId = `stream-${Date.now()}`;
        const placeholder: ChatMessage = {
          id: tempBotId,
          role: "assistant",
          text: "",
          streaming: true,
        };
        setMessages((prev) => [...prev, userMsg, placeholder]);

        await streamQuery(
          token,
          trimmed,
          {
            onMeta: (meta) => {
              const citations = mapRawCitations(meta.citations);
              setMessages((prev) =>
                prev.map((m) =>
                  m.id === tempBotId
                    ? {
                        ...m,
                        traceId: meta.trace_id,
                        strategy: meta.retrieval_strategy,
                        rewrittenQuery: meta.rewritten_query,
                        citations,
                        guardrailIssues: meta.guardrail_issues,
                      }
                    : m
                )
              );
            },
            onToken: (text) => {
              setMessages((prev) =>
                prev.map((m) =>
                  m.id === tempBotId ? { ...m, text: m.text + text } : m
                )
              );
            },
            onDone: (done) => {
              const groundedness =
                typeof done.eval_scores?.groundedness_score === "number"
                  ? done.eval_scores.groundedness_score
                  : undefined;
              setMessages((prev) =>
                prev.map((m) =>
                  m.id === tempBotId
                    ? {
                        ...m,
                        id: done.trace_id || tempBotId,
                        text: done.answer || m.text,
                        streaming: false,
                        latencyMs: done.latency_ms,
                        traceId: done.trace_id,
                        strategy: done.retrieval_strategy,
                        rewrittenQuery: done.rewritten_query,
                        citations: mapRawCitations(done.citations),
                        groundedness,
                        guardrailIssues: done.guardrail_issues,
                      }
                    : m
                )
              );
            },
          },
          sessionId,
          strategy,
          maxSources
        );
      } else {
        setMessages((prev) => [...prev, userMsg]);
        const res = await sendQuery(token, trimmed, sessionId, strategy, maxSources);
        const groundedness =
          typeof res.evalScores?.groundedness_score === "number"
            ? res.evalScores.groundedness_score
            : undefined;
        const botMsg: ChatMessage = {
          id: res.traceId,
          role: "assistant",
          text: res.answer,
          citations: res.citations,
          latencyMs: res.latencyMs,
          traceId: res.traceId,
          strategy: res.retrievalStrategy,
          rewrittenQuery: res.rewrittenQuery,
          groundedness,
          guardrailIssues: res.guardrailIssues,
        };
        setMessages((prev) => [...prev, botMsg]);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : "Query failed");
    } finally {
      setSending(false);
    }
  };

  return (
    <div className="grid grid-cols-1 lg:grid-cols-12 gap-4 h-[calc(100vh-135px)] min-h-[540px]">
      {/* Sessions Sidebar */}
      <aside className="lg:col-span-3 bg-slate-900 border border-slate-800 rounded-2xl p-3 flex flex-col gap-3 overflow-hidden">
        <button
          onClick={handleNewSession}
          className="w-full py-2 px-3 rounded-xl bg-indigo-600 hover:bg-indigo-500 text-white text-xs font-semibold flex items-center justify-center gap-1.5 cursor-pointer"
        >
          <Plus className="w-4 h-4" />
          New Session
        </button>

        <div className="text-[11px] font-semibold uppercase tracking-wider text-slate-400 px-1">
          Sessions ({sessions.length})
        </div>

        <div className="flex-1 overflow-y-auto space-y-1.5 pr-1">
          {sessions.length === 0 ? (
            <div className="text-xs text-slate-500 text-center py-8 px-2">
              No sessions yet. Start typing below to create one automatically.
            </div>
          ) : (
            sessions.map((s) => {
              const active = s.sessionId === activeSessionId;
              return (
                <div
                  key={s.sessionId}
                  className={`group flex items-center justify-between gap-2 p-2.5 rounded-xl border text-xs cursor-pointer transition ${
                    active
                      ? "bg-indigo-500/15 border-indigo-500/40 text-indigo-200"
                      : "bg-slate-950 border-slate-800/80 text-slate-300 hover:border-slate-700"
                  }`}
                  onClick={() => selectSession(s.sessionId)}
                >
                  <div className="flex items-center gap-2 min-w-0">
                    <MessageSquare className="w-3.5 h-3.5 shrink-0 text-slate-400" />
                    <div className="min-w-0">
                      <div className="font-mono truncate">{s.sessionId.slice(0, 12)}...</div>
                      <div className="text-[11px] text-slate-500">
                        {new Date(s.startedAt).toLocaleTimeString()} · {s.status}
                      </div>
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={(e) => {
                      e.stopPropagation();
                      handleDeleteSession(s.sessionId);
                    }}
                    className="opacity-0 group-hover:opacity-100 p-1 rounded text-slate-400 hover:text-rose-400 cursor-pointer"
                    title="End session"
                  >
                    <Trash2 className="w-3.5 h-3.5" />
                  </button>
                </div>
              );
            })
          )}
        </div>
      </aside>

      {/* Main Chat Pane */}
      <section className="lg:col-span-9 bg-slate-900 border border-slate-800 rounded-2xl flex flex-col overflow-hidden">
        {/* Controls Header */}
        <div className="px-4 py-3 border-b border-slate-800 flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2 text-xs text-slate-300">
            <Sparkles className="w-4 h-4 text-indigo-400" />
            <span>
              Pre-authorized scope: <strong className="text-emerald-400">{authorizedCount}</strong> document(s)
            </span>
          </div>

          <div className="flex flex-wrap items-center gap-3 text-xs">
            <button
              type="button"
              onClick={() => setUseStreaming((v) => !v)}
              className={`px-2.5 py-1 rounded-lg border flex items-center gap-1.5 cursor-pointer transition ${
                useStreaming
                  ? "bg-emerald-500/15 border-emerald-500/40 text-emerald-300"
                  : "bg-slate-950 border-slate-800 text-slate-400"
              }`}
              title="Toggle Server-Sent Events token streaming"
            >
              <Radio className="w-3 h-3" />
              SSE Stream: {useStreaming ? "ON" : "OFF"}
            </button>

            <label className="flex items-center gap-1.5 text-slate-400">
              Strategy:
              <select
                value={strategy}
                onChange={(e) => setStrategy(e.target.value as RetrievalStrategy)}
                className="px-2 py-1 rounded-lg bg-slate-950 border border-slate-800 text-slate-200"
              >
                <option value="auto">auto (hybrid + rerank)</option>
                <option value="hybrid">hybrid (RRF + rerank)</option>
                <option value="vector">vector (Milvus)</option>
                <option value="lexical">lexical (Elasticsearch)</option>
                <option value="graph">graph (Neo4j)</option>
              </select>
            </label>

            <label className="flex items-center gap-1.5 text-slate-400">
              Max sources:
              <select
                value={maxSources}
                onChange={(e) => setMaxSources(Number(e.target.value))}
                className="px-2 py-1 rounded-lg bg-slate-950 border border-slate-800 text-slate-200"
              >
                {[3, 5, 8, 10].map((n) => (
                  <option key={n} value={n}>
                    {n}
                  </option>
                ))}
              </select>
            </label>
          </div>
        </div>

        {/* Messages */}
        <div className="flex-1 overflow-y-auto p-4 space-y-4">
          {messages.length === 0 ? (
            <div className="h-full flex flex-col items-center justify-center text-center space-y-4 py-8">
              <div className="w-12 h-12 rounded-2xl bg-indigo-500/15 border border-indigo-500/30 flex items-center justify-center text-indigo-300">
                <BookOpen className="w-6 h-6" />
              </div>
              <div className="space-y-1 max-w-md">
                <h3 className="text-base font-semibold text-slate-100">Ask Your Enterprise Knowledge Base</h3>
                <p className="text-xs text-slate-400">
                  Retrieval runs in parallel across Milvus, Elasticsearch, and Neo4j—filtered strictly by OpenFGA and re-ranked.
                </p>
              </div>
              <div className="flex flex-wrap justify-center gap-2 max-w-2xl">
                {SAMPLE_PROMPTS.map((p) => (
                  <button
                    key={p}
                    onClick={() => submitQuery(p)}
                    className="px-3 py-1.5 rounded-xl bg-slate-950 hover:bg-slate-800 border border-slate-800 text-xs text-slate-300 cursor-pointer transition"
                  >
                    {p}
                  </button>
                ))}
              </div>
            </div>
          ) : (
            messages.map((msg) => (
              <div key={msg.id} className={`flex ${msg.role === "user" ? "justify-end" : "justify-start"}`}>
                <div
                  className={`max-w-3xl rounded-2xl px-4 py-3 text-sm space-y-2.5 ${
                    msg.role === "user"
                      ? "bg-indigo-600 text-white"
                      : "bg-slate-950 border border-slate-800 text-slate-200 w-full"
                  }`}
                >
                  <div className="whitespace-pre-wrap leading-relaxed">
                    {msg.text}
                    {msg.streaming && (
                      <span className="inline-block w-2 h-4 ml-1 align-middle bg-indigo-400 animate-pulse" />
                    )}
                  </div>

                  {msg.role === "assistant" && (
                    <div className="space-y-2 pt-1">
                      {msg.guardrailIssues && msg.guardrailIssues.length > 0 && (
                        <div className="px-2.5 py-1.5 rounded-lg bg-amber-500/10 border border-amber-500/30 text-amber-300 text-[11px] flex items-center gap-1.5">
                          <ShieldAlert className="w-3.5 h-3.5 shrink-0" />
                          <span>Guardrails: {msg.guardrailIssues.join(" · ")}</span>
                        </div>
                      )}

                      {msg.citations && msg.citations.length > 0 && (
                        <div className="space-y-1.5 border-t border-slate-800 pt-2">
                          <div className="text-[11px] font-semibold uppercase tracking-wider text-slate-400">
                            Authorized Citations ({msg.citations.length})
                          </div>
                          <div className="grid grid-cols-1 sm:grid-cols-2 gap-2">
                            {msg.citations.map((c) => (
                              <button
                                type="button"
                                key={`${msg.id}-c-${c.index}`}
                                onClick={() =>
                                  setPreviewCitation({
                                    documentId: c.documentId,
                                    title: c.documentTitle,
                                  })
                                }
                                className="text-left p-2.5 rounded-xl bg-slate-900 hover:bg-slate-800/80 border border-slate-800 hover:border-indigo-500/40 text-xs space-y-1 cursor-pointer transition"
                                title="Click to preview full authorized document"
                              >
                                <div className="flex items-center justify-between gap-2">
                                  <span className="font-semibold text-indigo-300 truncate">
                                    [{c.index}] {c.documentTitle}
                                  </span>
                                  {c.relevanceScore !== undefined && (
                                    <span className="font-mono text-[11px] text-slate-400 shrink-0">
                                      {c.relevanceScore.toFixed(4)}
                                    </span>
                                  )}
                                </div>
                                <p className="text-slate-400 line-clamp-2">{c.chunkPreview}</p>
                              </button>
                            ))}
                          </div>
                        </div>
                      )}

                      <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] text-slate-500 font-mono">
                        <div className="flex flex-wrap items-center gap-3">
                          {msg.latencyMs !== undefined && (
                            <span className="inline-flex items-center gap-1">
                              <Clock className="w-3 h-3" /> {msg.latencyMs} ms
                            </span>
                          )}
                          {msg.strategy && <span>strategy: {msg.strategy}</span>}
                          {msg.groundedness !== undefined && (
                            <span className="text-emerald-400">
                              grounded: {Math.round(msg.groundedness * 100)}%
                            </span>
                          )}
                          {msg.traceId && <span>trace: {msg.traceId.slice(0, 8)}</span>}
                        </div>

                        {msg.traceId && !msg.streaming && (
                          <div className="flex items-center gap-1">
                            <button
                              type="button"
                              onClick={() => handleFeedback(msg.traceId!, 1)}
                              className={`p-1 rounded cursor-pointer transition ${
                                msg.userRating === 1
                                  ? "bg-emerald-500/20 text-emerald-300"
                                  : "text-slate-500 hover:text-emerald-300"
                              }`}
                              title="Helpful answer"
                            >
                              <ThumbsUp className="w-3.5 h-3.5" />
                            </button>
                            <button
                              type="button"
                              onClick={() => handleFeedback(msg.traceId!, -1)}
                              className={`p-1 rounded cursor-pointer transition ${
                                msg.userRating === -1
                                  ? "bg-rose-500/20 text-rose-300"
                                  : "text-slate-500 hover:text-rose-300"
                              }`}
                              title="Needs improvement"
                            >
                              <ThumbsDown className="w-3.5 h-3.5" />
                            </button>
                          </div>
                        )}
                      </div>
                    </div>
                  )}
                </div>
              </div>
            ))
          )}

          {sending && !useStreaming && (
            <div className="flex justify-start">
              <div className="px-4 py-3 rounded-2xl bg-slate-950 border border-slate-800 text-xs text-slate-400">
                Checking OpenFGA permissions, searching Milvus + Elasticsearch + Neo4j, and synthesizing answer...
              </div>
            </div>
          )}
        </div>

        {/* Input Form */}
        <form
          onSubmit={(e) => {
            e.preventDefault();
            submitQuery(input);
          }}
          className="p-3 border-t border-slate-800 space-y-2"
        >
          {error && (
            <div className="flex items-center gap-2 px-3 py-2 rounded-xl bg-rose-500/10 border border-rose-500/30 text-rose-300 text-xs">
              <AlertCircle className="w-4 h-4 shrink-0" />
              <span>{error}</span>
            </div>
          )}
          <div className="flex items-center gap-2">
            <input
              type="text"
              value={input}
              onChange={(e) => setInput(e.target.value)}
              placeholder="Ask a question across your authorized documents..."
              className="flex-1 px-4 py-2.5 rounded-xl bg-slate-950 border border-slate-800 text-sm text-slate-100 focus:outline-none focus:border-indigo-500"
            />
            <button
              type="submit"
              disabled={sending || !input.trim()}
              className="px-4 py-2.5 rounded-xl bg-indigo-600 hover:bg-indigo-500 disabled:opacity-40 text-white text-sm font-semibold flex items-center gap-1.5 cursor-pointer"
            >
              <Send className="w-4 h-4" />
              Send
            </button>
          </div>
        </form>
      </section>

      {previewCitation && (
        <DocumentPreviewModal
          token={token}
          documentId={previewCitation.documentId}
          fallbackTitle={previewCitation.title}
          onClose={() => setPreviewCitation(null)}
        />
      )}
    </div>
  );
}
