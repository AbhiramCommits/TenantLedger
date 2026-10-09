import "./style.css";
import { ApiError, Account, LedgerEntry, TenantLedgerApi } from "./api";

function byId<T extends HTMLElement>(id: string): T {
  const element = document.getElementById(id);
  if (!element) throw new Error(`Missing element #${id}`);
  return element as T;
}

function message(error: unknown): string {
  if (error instanceof ApiError) return `HTTP ${error.status}: ${error.message}`;
  if (error instanceof Error) return error.message;
  return String(error);
}

const api = new TenantLedgerApi();

// Tenant switcher panel -------------------------------------------------------
const tenantSelect = byId<HTMLSelectElement>("tenant-select");
const tenantForm = byId<HTMLFormElement>("tenant-form");
const tenantSlug = byId<HTMLInputElement>("tenant-slug");
const tenantName = byId<HTMLInputElement>("tenant-name");

// Ledger entries panel --------------------------------------------------------
const accountSelect = byId<HTMLSelectElement>("account-select");
const fromInput = byId<HTMLInputElement>("from-input");
const toInput = byId<HTMLInputElement>("to-input");
const entriesBody = byId<HTMLTableSectionElement>("entries-body");
const entriesStatus = byId<HTMLParagraphElement>("entries-status");
const entriesPrev = byId<HTMLButtonElement>("entries-prev");
const entriesNext = byId<HTMLButtonElement>("entries-next");

// Reconciliation panel --------------------------------------------------------
const reconRun = byId<HTMLButtonElement>("recon-run");
const reconStatus = byId<HTMLPreElement>("recon-status");

// Audit panel -----------------------------------------------------------------
const auditEntity = byId<HTMLInputElement>("audit-entity");
const auditLoad = byId<HTMLButtonElement>("audit-load");
const auditList = byId<HTMLUListElement>("audit-list");

let cursorStack: Array<string | undefined> = [];
let nextCursor: string | null = null;

function isoFromLocal(value: string): string | undefined {
  if (!value) return undefined;
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? undefined : parsed.toISOString();
}

async function loadTenants(preferredSlug?: string): Promise<void> {
  const tenants = await api.listTenants();
  tenantSelect.innerHTML = "";
  for (const tenant of tenants) {
    const option = document.createElement("option");
    option.value = tenant.slug;
    option.textContent = `${tenant.name} (${tenant.slug})`;
    tenantSelect.appendChild(option);
  }
  const slug = preferredSlug ?? localStorage.getItem("tl.tenant") ?? tenants[0]?.slug ?? "";
  if (slug) {
    tenantSelect.value = slug;
    api.setTenant(slug);
    localStorage.setItem("tl.tenant", slug);
  }
}

async function loadAccounts(): Promise<void> {
  const accounts: Account[] = await api.listAccounts();
  accountSelect.innerHTML = "";
  for (const account of accounts) {
    const option = document.createElement("option");
    option.value = account.code;
    option.textContent = `${account.code} (${account.currency})`;
    accountSelect.appendChild(option);
  }
}

function renderEntries(entries: LedgerEntry[]): void {
  entriesBody.innerHTML = "";
  for (const entry of entries) {
    const row = document.createElement("tr");
    const cells = [
      new Date(entry.occurredAt).toISOString(),
      entry.accountCode,
      entry.direction,
      entry.amountMinor.toLocaleString(),
      entry.externalRef ?? "",
      String(entry.version),
    ];
    for (const value of cells) {
      const cell = document.createElement("td");
      cell.textContent = value;
      row.appendChild(cell);
    }
    entriesBody.appendChild(row);
  }
}

async function loadEntries(cursor?: string): Promise<void> {
  const accountCode = accountSelect.value;
  if (!accountCode) {
    entriesStatus.textContent = "No account selected.";
    return;
  }
  const from = isoFromLocal(fromInput.value);
  const to = isoFromLocal(toInput.value);
  entriesStatus.textContent = "Loading…";
  try {
    const page = await api.listEntries({ accountCode, from, to, cursor, limit: 25 });
    renderEntries(page.items);
    nextCursor = page.nextCursor;
    entriesNext.disabled = nextCursor === null;
    entriesPrev.disabled = cursorStack.length === 0;
    entriesStatus.textContent = `${page.items.length} rows; next cursor: ${nextCursor ?? "end"}`;
  } catch (error) {
    entriesStatus.textContent = message(error);
  }
}

async function loadAudit(): Promise<void> {
  auditList.innerHTML = "";
  try {
    const events = await api.listAudit(auditEntity.value.trim() || undefined);
    for (const event of events) {
      const item = document.createElement("li");
      item.textContent = `[${event.at}] ${event.actor ?? "?"} ${event.action} ${event.entityType}#${event.entityId ?? "-"} before=${JSON.stringify(event.before)} after=${JSON.stringify(event.after)}`;
      auditList.appendChild(item);
    }
    if (events.length === 0) {
      const item = document.createElement("li");
      item.textContent = "No audit events.";
      auditList.appendChild(item);
    }
  } catch (error) {
    const item = document.createElement("li");
    item.textContent = message(error);
    auditList.appendChild(item);
  }
}

async function pollRun(id: string): Promise<void> {
  for (let attempt = 0; attempt < 120; attempt += 1) {
    const run = await api.getRun(id);
    reconStatus.textContent = JSON.stringify(run, null, 2);
    if (run.status !== "RUNNING") return;
    await new Promise((resolve) => setTimeout(resolve, 1000));
  }
}

// Wiring ----------------------------------------------------------------------
tenantSelect.addEventListener("change", async () => {
  api.setTenant(tenantSelect.value);
  localStorage.setItem("tl.tenant", tenantSelect.value);
  cursorStack = [];
  await loadAccounts();
  await loadEntries();
});

tenantForm.addEventListener("submit", async (event) => {
  event.preventDefault();
  try {
    await api.createTenant(tenantSlug.value.trim(), tenantName.value.trim());
    tenantSlug.value = "";
    tenantName.value = "";
    await loadTenants();
  } catch (error) {
    window.alert(message(error));
  }
});

byId<HTMLButtonElement>("entries-load").addEventListener("click", () => {
  cursorStack = [];
  void loadEntries();
});

entriesNext.addEventListener("click", () => {
  if (nextCursor) {
    cursorStack.push(nextCursor);
  }
  void loadEntries(cursorStack[cursorStack.length - 1]);
});

entriesPrev.addEventListener("click", () => {
  cursorStack.pop();
  void loadEntries(cursorStack[cursorStack.length - 1]);
});

reconRun.addEventListener("click", async () => {
  reconStatus.textContent = "Starting…";
  try {
    const run = await api.runReconciliation();
    reconStatus.textContent = JSON.stringify(run, null, 2);
    await pollRun(run.id);
  } catch (error) {
    reconStatus.textContent = message(error);
  }
});

auditLoad.addEventListener("click", () => void loadAudit());

async function bootstrap(): Promise<void> {
  try {
    await loadTenants();
    await loadAccounts();
    await loadEntries();
  } catch (error) {
    entriesStatus.textContent = message(error);
  }
}

void bootstrap();
