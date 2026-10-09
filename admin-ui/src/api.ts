const DEFAULT_BASE = (import.meta.env.VITE_API_BASE as string | undefined) ?? "http://localhost:8080";

export interface Tenant {
  id: string;
  slug: string;
  name: string;
  createdAt: string;
}

export interface Account {
  id: string;
  code: string;
  currency: string;
  createdAt: string;
}

export interface LedgerEntry {
  id: string;
  accountId: string;
  accountCode: string;
  occurredAt: string;
  amountMinor: number;
  direction: "DEBIT" | "CREDIT";
  externalRef: string | null;
  version: number;
  createdAt: string;
}

export interface EntryPage {
  items: LedgerEntry[];
  nextCursor: string | null;
}

export type ReconciliationStatus = "RUNNING" | "COMPLETED" | "FAILED";

export interface ReconciliationRun {
  id: string;
  status: ReconciliationStatus;
  rangeFrom: string;
  rangeTo: string;
  rowsScanned: number;
  chunksProcessed: number;
  durationMs: number;
  dailyBalanceRows: number;
  discrepancyCount: number;
  startedAt: string;
  finishedAt: string | null;
  error: string | null;
}

export interface AuditEvent {
  id: number;
  actor: string | null;
  action: string;
  entityType: string;
  entityId: string | null;
  before: unknown;
  after: unknown;
  at: string;
}

export interface EntryQuery {
  accountCode: string;
  from?: string;
  to?: string;
  cursor?: string;
  limit?: number;
}

export interface CreateEntryInput {
  accountCode: string;
  occurredAt: string;
  amountMinor: number;
  direction: "DEBIT" | "CREDIT";
  externalRef?: string;
}

export class ApiError extends Error {
  constructor(
    public readonly status: number,
    message: string,
  ) {
    super(message);
    this.name = "ApiError";
  }
}

export class TenantLedgerApi {
  private tenantSlug: string | null = null;

  constructor(private readonly baseUrl: string = DEFAULT_BASE) {}

  setTenant(slug: string | null): void {
    this.tenantSlug = slug;
  }

  getTenant(): string | null {
    return this.tenantSlug;
  }

  private headers(extra: Record<string, string> = {}): Record<string, string> {
    const headers: Record<string, string> = { "Content-Type": "application/json", ...extra };
    if (this.tenantSlug) {
      headers["X-Tenant-Slug"] = this.tenantSlug;
    }
    return headers;
  }

  private async request<T>(path: string, init: RequestInit = {}): Promise<T> {
    const response = await fetch(`${this.baseUrl}${path}`, init);
    const text = await response.text();
    if (!response.ok) {
      let message = text;
      try {
        const problem = JSON.parse(text) as { detail?: string; title?: string };
        message = problem.detail ?? problem.title ?? text;
      } catch {
        // keep raw text
      }
      throw new ApiError(response.status, message);
    }
    return (text ? (JSON.parse(text) as T) : (undefined as T));
  }

  listTenants(): Promise<Tenant[]> {
    return this.request<Tenant[]>("/api/v1/tenants");
  }

  createTenant(slug: string, name: string): Promise<Tenant> {
    return this.request<Tenant>("/api/v1/tenants", {
      method: "POST",
      headers: this.headers(),
      body: JSON.stringify({ slug, name }),
    });
  }

  listAccounts(): Promise<Account[]> {
    return this.request<Account[]>("/api/v1/accounts", { headers: this.headers() });
  }

  createAccount(code: string, currency: string): Promise<Account> {
    return this.request<Account>("/api/v1/accounts", {
      method: "POST",
      headers: this.headers(),
      body: JSON.stringify({ code, currency }),
    });
  }

  listEntries(query: EntryQuery): Promise<EntryPage> {
    const params = new URLSearchParams({
      accountCode: query.accountCode,
      limit: String(query.limit ?? 25),
    });
    if (query.from) params.set("from", query.from);
    if (query.to) params.set("to", query.to);
    if (query.cursor) params.set("cursor", query.cursor);
    return this.request<EntryPage>(`/api/v1/ledger/entries?${params.toString()}`, {
      headers: this.headers(),
    });
  }

  createEntry(input: CreateEntryInput, idempotencyKey: string): Promise<LedgerEntry> {
    return this.request<LedgerEntry>("/api/v1/ledger/entries", {
      method: "POST",
      headers: this.headers({ "Idempotency-Key": idempotencyKey }),
      body: JSON.stringify(input),
    });
  }

  runReconciliation(from?: string, to?: string): Promise<ReconciliationRun> {
    return this.request<ReconciliationRun>("/api/v1/reconciliation/runs", {
      method: "POST",
      headers: this.headers(),
      body: JSON.stringify({ from, to }),
    });
  }

  getRun(id: string): Promise<ReconciliationRun> {
    return this.request<ReconciliationRun>(`/api/v1/reconciliation/runs/${id}`, {
      headers: this.headers(),
    });
  }

  listAudit(entityId?: string, limit = 25): Promise<AuditEvent[]> {
    const params = new URLSearchParams({ limit: String(limit) });
    if (entityId) params.set("entityId", entityId);
    return this.request<AuditEvent[]>(`/api/v1/audit?${params.toString()}`, {
      headers: this.headers(),
    });
  }
}
