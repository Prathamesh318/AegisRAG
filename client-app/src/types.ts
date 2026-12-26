export interface UserProfile {
  userId: string;
  username: string;
  email: string;
  roles: string[];
  authorizedDocumentCount: number;
  authorizedDocumentIds: string[];
}

export interface DocumentItem {
  documentId: string;
  title: string;
  mimeType?: string;
  filePath?: string;
  sourceId?: string;
  ingestionStatus: string;
  chunkCount: number;
  ingestedAt?: string;
  createdAt?: string;
}

export interface SessionItem {
  sessionId: string;
  userId: string;
  startedAt: string;
  endedAt?: string;
  status: string;
}

export interface Citation {
  index: number;
  documentTitle: string;
  chunkPreview: string;
  documentId: string;
  relevanceScore?: number;
}

export interface QueryResponse {
  answer: string;
  citations: Citation[];
  traceId: string;
  latencyMs: number;
  retrievalStrategy: string;
  rewrittenQuery?: string;
  sessionId?: string;
  evalScores?: Record<string, unknown>;
  guardrailIssues?: string[];
}

export interface QueryTraceItem {
  traceId: string;
  sessionId?: string;
  userId: string;
  originalQuery: string;
  rewrittenQuery?: string;
  llmResponse: string;
  latencyMs?: number;
  retrievalStrategy?: string;
  evalScores?: string;
  createdAt: string;
}

export interface IngestStatusResponse {
  documentId: string;
  title?: string;
  status: string;
  chunkCount?: string;
  retryCount?: string;
  errorMessage?: string;
  message?: string;
}

export interface FailedDocumentItem {
  documentId: string;
  title: string;
  filePath?: string;
  mimeType?: string;
  lastError?: string;
  retryCount: number;
  createdAt?: string;
}

export interface FailedIngestionsResponse {
  dlqQueue: string;
  dlqMessageCount: number;
  failedDocuments: FailedDocumentItem[];
}

export interface PermissionEntry {
  subjectType: string;
  subjectId: string;
  relation: string;
  source?: string;
  syncedAt?: string;
}

export interface DocumentPermissionsResponse {
  documentId: string;
  documentTitle: string;
  permissions: PermissionEntry[];
}

export interface DocumentExplainResponse {
  documentId: string;
  documentTitle: string;
  expandTree: Record<string, unknown>;
  directTuples: PermissionEntry[];
  userEvaluation?: {
    userId: string;
    canView: boolean;
    canEdit: boolean;
    owner: boolean;
    blocked: boolean;
    memberOfGroups: string[];
  };
}

export interface AuditEventItem {
  eventId: string;
  eventType: string;
  actorId: string;
  actorType: string;
  resourceType?: string;
  resourceId?: string;
  action: string;
  decision?: "ALLOW" | "DENY" | null;
  reason?: string;
  context?: string;
  timestamp: string;
}

export interface GroupItem {
  groupId: string;
  name: string;
  groupType: string;
  description?: string;
  members: PermissionEntry[];
}

export interface AnalyticsSummary {
  totalDocuments: number;
  indexedDocuments: number;
  pendingDocuments: number;
  totalChunks: number;
  totalQueries: number;
  avgLatencyMs: number;
  p95LatencyMs: number;
  avgGroundedness: number;
  positiveFeedback: number;
  negativeFeedback: number;
  totalAuditEvents: number;
}

export interface DocumentContentResponse {
  documentId: string;
  title: string;
  source: string;
  mimeType?: string;
  downloadable: boolean;
  content: string;
}

export interface FolderItem {
  folderId: string;
  permissions: PermissionEntry[];
  documents: Array<{ documentId: string; title: string }>;
}

export interface StreamMetaPayload {
  trace_id: string;
  retrieval_strategy: string;
  rewritten_query?: string;
  citations: Array<{
    index: number;
    document_title: string;
    chunk_preview: string;
    document_id: string;
    relevance_score?: number;
  }>;
  guardrail_issues?: string[];
}

export interface StreamDonePayload extends StreamMetaPayload {
  answer: string;
  latency_ms: number;
  eval_scores?: Record<string, unknown>;
}

export type RetrievalStrategy = "auto" | "hybrid" | "vector" | "lexical" | "graph";
