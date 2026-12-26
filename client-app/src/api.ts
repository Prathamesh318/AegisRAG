import type {
  AnalyticsSummary,
  AuditEventItem,
  Citation,
  DocumentContentResponse,
  DocumentExplainResponse,
  DocumentItem,
  DocumentPermissionsResponse,
  FailedIngestionsResponse,
  FolderItem,
  GroupItem,
  IngestStatusResponse,
  QueryResponse,
  QueryTraceItem,
  RetrievalStrategy,
  SessionItem,
  StreamDonePayload,
  StreamMetaPayload,
  UserProfile,
} from "./types";

export class ApiError extends Error {
  status: number;
  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

async function request<T>(url: string, options: RequestInit = {}): Promise<T> {
  const res = await fetch(url, options);
  const text = await res.text();

  if (!res.ok) {
    let msg = `HTTP ${res.status}`;
    if (text) {
      try {
        const parsed = JSON.parse(text);
        msg = parsed.message || parsed.error_description || parsed.error || msg;
      } catch {
        msg = text.slice(0, 200);
      }
    }
    throw new ApiError(res.status, msg);
  }

  if (!text) return undefined as T;
  return JSON.parse(text) as T;
}

function authHeaders(token: string, json = true): HeadersInit {
  const headers: Record<string, string> = {
    Authorization: `Bearer ${token}`,
  };
  if (json) {
    headers["Content-Type"] = "application/json";
  }
  return headers;
}

export function mapRawCitations(raw?: StreamMetaPayload["citations"]): Citation[] {
  if (!raw) return [];
  return raw.map((c) => ({
    index: c.index,
    documentTitle: c.document_title,
    chunkPreview: c.chunk_preview,
    documentId: c.document_id,
    relevanceScore: c.relevance_score,
  }));
}

export async function loginWithPassword(username: string, password: string): Promise<string> {
  const body = new URLSearchParams({
    client_id: "rag-api",
    username,
    password,
    grant_type: "password",
  });

  const data = await request<{ access_token: string }>(
    "/realms/rebac-rag/protocol/openid-connect/token",
    {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body,
    }
  );
  return data.access_token;
}

export async function getMe(token: string): Promise<UserProfile> {
  return request<UserProfile>("/api/v1/auth/me", {
    headers: authHeaders(token, false),
  });
}

export async function getDocuments(token: string): Promise<DocumentItem[]> {
  return request<DocumentItem[]>("/api/v1/documents", {
    headers: authHeaders(token, false),
  });
}

export async function getDocumentById(token: string, documentId: string): Promise<DocumentItem> {
  return request<DocumentItem>(`/api/v1/documents/${encodeURIComponent(documentId)}`, {
    headers: authHeaders(token, false),
  });
}

export async function listSessions(token: string): Promise<SessionItem[]> {
  return request<SessionItem[]>("/api/v1/sessions", {
    headers: authHeaders(token, false),
  });
}

export async function createSession(token: string): Promise<SessionItem> {
  return request<SessionItem>("/api/v1/sessions", {
    method: "POST",
    headers: authHeaders(token, false),
  });
}

export async function getSessionHistory(token: string, sessionId: string): Promise<QueryTraceItem[]> {
  return request<QueryTraceItem[]>(`/api/v1/sessions/${encodeURIComponent(sessionId)}/history`, {
    headers: authHeaders(token, false),
  });
}

export async function deleteSession(token: string, sessionId: string): Promise<void> {
  return request<void>(`/api/v1/sessions/${encodeURIComponent(sessionId)}`, {
    method: "DELETE",
    headers: authHeaders(token, false),
  });
}

export async function sendQuery(
  token: string,
  query: string,
  sessionId?: string,
  retrievalStrategy: RetrievalStrategy = "auto",
  maxSources = 5
): Promise<QueryResponse> {
  return request<QueryResponse>("/api/v1/query", {
    method: "POST",
    headers: authHeaders(token),
    body: JSON.stringify({
      query,
      sessionId: sessionId || null,
      options: {
        retrievalStrategy,
        maxSources,
        stream: false,
      },
    }),
  });
}

export async function streamQuery(
  token: string,
  query: string,
  handlers: {
    onMeta: (meta: StreamMetaPayload) => void;
    onToken: (text: string) => void;
    onDone: (done: StreamDonePayload) => void;
  },
  sessionId?: string,
  retrievalStrategy: RetrievalStrategy = "auto",
  maxSources = 5
): Promise<void> {
  const res = await fetch("/api/v1/query/stream", {
    method: "POST",
    headers: {
      Authorization: `Bearer ${token}`,
      "Content-Type": "application/json",
      Accept: "text/event-stream",
    },
    body: JSON.stringify({
      query,
      sessionId: sessionId || null,
      options: {
        retrievalStrategy,
        maxSources,
        stream: true,
      },
    }),
  });

  if (!res.ok) {
    const errText = await res.text();
    throw new ApiError(res.status, errText || `HTTP ${res.status}`);
  }
  if (!res.body) {
    throw new Error("Streaming response body is empty");
  }

  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";

  const processBlock = (block: string) => {
    const lines = block.split(/\r?\n/);
    let eventName = "message";
    const dataParts: string[] = [];

    for (const line of lines) {
      if (line.startsWith("event:")) {
        eventName = line.slice(6).trim();
      } else if (line.startsWith("data:")) {
        dataParts.push(line.slice(5).trimStart());
      }
    }
    if (dataParts.length === 0) return;

    const payload = JSON.parse(dataParts.join("\n"));
    if (eventName === "meta") {
      handlers.onMeta(payload as StreamMetaPayload);
    } else if (eventName === "token") {
      if (typeof payload.text === "string") {
        handlers.onToken(payload.text);
      }
    } else if (eventName === "done") {
      handlers.onDone(payload as StreamDonePayload);
    }
  };

  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });
    const parts = buffer.split(/\r?\n\r?\n/);
    buffer = parts.pop() || "";
    for (const part of parts) {
      if (part.trim()) processBlock(part);
    }
  }
  if (buffer.trim()) {
    processBlock(buffer);
  }
}

export async function submitQueryFeedback(
  token: string,
  traceId: string,
  rating: 1 | -1,
  comment?: string
): Promise<{ traceId: string; evalScores: Record<string, unknown> }> {
  return request<{ traceId: string; evalScores: Record<string, unknown> }>(
    `/api/v1/query/${encodeURIComponent(traceId)}/feedback`,
    {
      method: "POST",
      headers: authHeaders(token),
      body: JSON.stringify({ rating, comment }),
    }
  );
}

export async function uploadDocument(
  token: string,
  file: File,
  title?: string
): Promise<IngestStatusResponse> {
  const form = new FormData();
  form.append("file", file);
  if (title && title.trim()) {
    form.append("title", title.trim());
  }

  return request<IngestStatusResponse>("/api/v1/admin/documents/upload", {
    method: "POST",
    headers: authHeaders(token, false),
    body: form,
  });
}

export async function ingestInlineDocument(
  token: string,
  title: string,
  content: string,
  filePath?: string
): Promise<IngestStatusResponse> {
  return request<IngestStatusResponse>("/api/v1/admin/ingest", {
    method: "POST",
    headers: authHeaders(token),
    body: JSON.stringify({
      title,
      content,
      filePath: filePath || undefined,
      mimeType: "text/plain",
      sourceId: "local-docs",
    }),
  });
}

export async function getIngestionStatus(
  token: string,
  documentId: string
): Promise<IngestStatusResponse> {
  return request<IngestStatusResponse>(
    `/api/v1/admin/documents/${encodeURIComponent(documentId)}/status`,
    { headers: authHeaders(token, false) }
  );
}

export async function grantPermission(
  token: string,
  documentId: string,
  subjectType: "user" | "group",
  subjectId: string,
  relation: string
): Promise<void> {
  return request<void>(
    `/api/v1/documents/${encodeURIComponent(documentId)}/permissions/grant`,
    {
      method: "POST",
      headers: authHeaders(token),
      body: JSON.stringify({ subjectType, subjectId, relation }),
    }
  );
}

export async function revokePermission(
  token: string,
  documentId: string,
  subjectType: "user" | "group",
  subjectId: string,
  relation: string
): Promise<void> {
  return request<void>(
    `/api/v1/documents/${encodeURIComponent(documentId)}/permissions/revoke`,
    {
      method: "POST",
      headers: authHeaders(token),
      body: JSON.stringify({ subjectType, subjectId, relation }),
    }
  );
}

export async function getDocumentPermissions(
  token: string,
  documentId: string
): Promise<DocumentPermissionsResponse> {
  return request<DocumentPermissionsResponse>(
    `/api/v1/documents/${encodeURIComponent(documentId)}/permissions`,
    { headers: authHeaders(token, false) }
  );
}

export async function explainDocumentAccess(
  token: string,
  documentId: string,
  userId?: string
): Promise<DocumentExplainResponse> {
  const qs = userId && userId.trim() ? `?userId=${encodeURIComponent(userId.trim())}` : "";
  return request<DocumentExplainResponse>(
    `/api/v1/admin/documents/${encodeURIComponent(documentId)}/explain${qs}`,
    { headers: authHeaders(token, false) }
  );
}

export async function deleteDocument(
  token: string,
  documentId: string
): Promise<{ documentId: string; status: string; tuplesDeleted: number }> {
  return request<{ documentId: string; status: string; tuplesDeleted: number }>(
    `/api/v1/admin/documents/${encodeURIComponent(documentId)}`,
    {
      method: "DELETE",
      headers: authHeaders(token, false),
    }
  );
}

export async function getAuditEvents(
  token: string,
  filters?: { eventType?: string; actorId?: string; decision?: string; limit?: number }
): Promise<AuditEventItem[]> {
  const params = new URLSearchParams();
  if (filters?.eventType) params.set("eventType", filters.eventType);
  if (filters?.actorId) params.set("actorId", filters.actorId);
  if (filters?.decision) params.set("decision", filters.decision);
  if (filters?.limit) params.set("limit", String(filters.limit));
  const qs = params.toString() ? `?${params.toString()}` : "";
  return request<AuditEventItem[]>(`/api/v1/admin/audit${qs}`, {
    headers: authHeaders(token, false),
  });
}

export async function getGroups(token: string): Promise<GroupItem[]> {
  return request<GroupItem[]>("/api/v1/admin/groups", {
    headers: authHeaders(token, false),
  });
}

export async function addGroupMember(
  token: string,
  groupId: string,
  memberId: string,
  memberType: "user" | "group" = "user"
): Promise<void> {
  await request<unknown>(
    `/api/v1/admin/groups/${encodeURIComponent(groupId)}/members`,
    {
      method: "POST",
      headers: authHeaders(token),
      body: JSON.stringify({ memberId, memberType, relation: "member" }),
    }
  );
}

export async function removeGroupMember(
  token: string,
  groupId: string,
  memberId: string,
  memberType: "user" | "group" = "user"
): Promise<void> {
  await request<unknown>(
    `/api/v1/admin/groups/${encodeURIComponent(groupId)}/members/${encodeURIComponent(memberId)}?memberType=${encodeURIComponent(memberType)}`,
    {
      method: "DELETE",
      headers: authHeaders(token, false),
    }
  );
}

export async function getAnalytics(token: string): Promise<AnalyticsSummary> {
  return request<AnalyticsSummary>("/api/v1/admin/analytics", {
    headers: authHeaders(token, false),
  });
}

export async function getDocumentContent(
  token: string,
  documentId: string
): Promise<DocumentContentResponse> {
  return request<DocumentContentResponse>(
    `/api/v1/documents/${encodeURIComponent(documentId)}/content`,
    { headers: authHeaders(token, false) }
  );
}

export async function downloadDocumentBlob(
  token: string,
  documentId: string,
  fallbackFilename: string
): Promise<void> {
  const res = await fetch(
    `/api/v1/documents/${encodeURIComponent(documentId)}/content?download=true`,
    { headers: authHeaders(token, false) }
  );
  if (!res.ok) {
    throw new ApiError(res.status, `Download failed (HTTP ${res.status})`);
  }
  const blob = await res.blob();
  const disp = res.headers.get("Content-Disposition") || "";
  const match = disp.match(/filename="?([^"]+)"?/i);
  const filename = match?.[1] || fallbackFilename || `${documentId}.txt`;

  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}

export async function getFolders(token: string): Promise<FolderItem[]> {
  return request<FolderItem[]>("/api/v1/admin/folders", {
    headers: authHeaders(token, false),
  });
}

export async function updateFolderPermission(
  token: string,
  folderId: string,
  subjectType: "user" | "group" | "folder",
  subjectId: string,
  relation: string,
  action: "grant" | "revoke" = "grant"
): Promise<void> {
  await request<unknown>(
    `/api/v1/admin/folders/${encodeURIComponent(folderId)}/permissions`,
    {
      method: "POST",
      headers: authHeaders(token),
      body: JSON.stringify({ subjectType, subjectId, relation, action }),
    }
  );
}

export async function setDocumentFolder(
  token: string,
  documentId: string,
  folderId: string,
  action: "attach" | "detach" = "attach"
): Promise<void> {
  await request<unknown>(
    `/api/v1/admin/documents/${encodeURIComponent(documentId)}/folder`,
    {
      method: "POST",
      headers: authHeaders(token),
      body: JSON.stringify({ folderId, action }),
    }
  );
}

export async function getFailedIngestions(token: string): Promise<FailedIngestionsResponse> {
  return request<FailedIngestionsResponse>("/api/v1/admin/documents/failed", {
    headers: authHeaders(token, false),
  });
}

export async function retryFailedDocument(
  token: string,
  documentId: string
): Promise<{ documentId: string; status: string; replayedFromDlq: boolean }> {
  return request<{ documentId: string; status: string; replayedFromDlq: boolean }>(
    `/api/v1/admin/documents/${encodeURIComponent(documentId)}/retry`,
    {
      method: "POST",
      headers: authHeaders(token, false),
    }
  );
}

export async function replayAllDlq(
  token: string
): Promise<{ replayedCount: number; remainingDlqCount: number }> {
  return request<{ replayedCount: number; remainingDlqCount: number }>(
    "/api/v1/admin/dlq/replay-all",
    {
      method: "POST",
      headers: authHeaders(token, false),
    }
  );
}

export async function purgeDlq(
  token: string
): Promise<{ dlqQueue: string; purgedCount: number; remainingDlqCount: number }> {
  return request<{ dlqQueue: string; purgedCount: number; remainingDlqCount: number }>(
    "/api/v1/admin/dlq",
    {
      method: "DELETE",
      headers: authHeaders(token, false),
    }
  );
}
