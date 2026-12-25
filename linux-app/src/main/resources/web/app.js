"use strict";

const $ = (id) => document.getElementById(id);

function readThemePreference() {
  try {
    const saved = localStorage.getItem("qlipbod-theme");
    return ["system", "light", "dark"].includes(saved) ? saved : "system";
  } catch (_) {
    return "system";
  }
}
function applyTheme(preference) {
  const theme = ["system", "light", "dark"].includes(preference)
    ? preference
    : "system";
  if (theme === "system") document.documentElement.removeAttribute("data-theme");
  else document.documentElement.dataset.theme = theme;
  for (const select of [$("theme-select"), $("owner-theme-select")])
    if (select) select.value = theme;
  try {
    localStorage.setItem("qlipbod-theme", theme);
  } catch (_) {
    // The UI still works when browser storage is unavailable.
  }
}
applyTheme(readThemePreference());
for (const select of [$("theme-select"), $("owner-theme-select")])
  select?.addEventListener("change", () => applyTheme(select.value));

const fragment = new URLSearchParams(location.hash.slice(1));
let ownerToken = fragment.get("owner") || "";
let authenticated = false;
let owner = false;
let paused = false;
let remoteOrigin = false;
let mode = "none";
let refreshing = false;
let sending = false;
let ownerSending = false;
let revision = null;
let hiddenRevision = null;
let inviteExpires = 0;
let ownerPage = "overview";
let historyEntries = [];
let historyRetentionDays = 30;
let historyFilter = "all";
let historyQuery = "";
let settingsState = { syncSensitive: false, historyRetentionDays: 30 };
history.replaceState(null, "", location.pathname);
if (fragment.has("invite")) $("invite-code").value = fragment.get("invite");

function notice(message, error = false) {
  const element = $("notice");
  element.textContent = message;
  element.classList.toggle("error", error);
  element.hidden = !message;
}

function connection(text, state = "") {
  for (const element of document.querySelectorAll("[data-connection]")) {
    element.textContent = text;
    element.className = state ? `status ${state}` : "status";
  }
}

function syncConnection() {
  if (!authenticated) {
    connection("Not connected");
    return;
  }
  connection(
    paused ? "Desktop paused" : "Connected locally",
    paused ? "paused" : "connected",
  );
}

function controls() {
  const draft = $("draft")?.value || "";
  $("send-button").disabled =
    !authenticated || owner || paused || sending || !draft.length;
  $("paste-button").disabled = !authenticated || owner || paused;
  $("copy-button").disabled =
    !authenticated || owner || paused || !$("received").value.length;
  $("paused-banner").hidden = !paused;
  const size = new TextEncoder().encode(draft).length;
  $("draft-size").textContent =
    size < 1024 ? `${size} bytes` : `${(size / 1024).toFixed(1)} KB`;

  const ownerDraft = $("owner-draft")?.value || "";
  $("owner-send-button").disabled =
    !authenticated || !owner || paused || ownerSending || !ownerDraft.length;
  $("owner-paste-button").disabled = !authenticated || !owner || paused;
  $("capture-button").disabled = !authenticated || !owner || paused;
  $("owner-paused-banner").hidden = !paused;
  const ownerSize = new TextEncoder().encode(ownerDraft).length;
  $("owner-draft-size").textContent =
    ownerSize < 1024
      ? `${ownerSize} bytes`
      : `${(ownerSize / 1024).toFixed(1)} KB`;
}

async function api(path, { method = "GET", body, raw = false } = {}) {
  const headers = { "X-Qlipbod-Request": "1" };
  if (ownerToken) headers.Authorization = `Bearer ${ownerToken}`;
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const abort = new AbortController();
  const timeout = setTimeout(() => abort.abort(), 10000);
  try {
    const response = await fetch(path, {
      method,
      headers,
      credentials: "same-origin",
      cache: "no-store",
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: abort.signal,
    });
    if (!response.ok) {
      const payload = await response.json().catch(() => ({}));
      const error = new Error(
        payload.error || `Desktop request failed (${response.status}).`,
      );
      error.status = response.status;
      throw error;
    }
    return raw ? response.blob() : response.json();
  } finally {
    clearTimeout(timeout);
  }
}

function handleOwnerError(error, fallback = "The desktop could not complete that request.") {
  if (error?.status === 401) {
    clearSession(
      "Owner session ended. Reopen the current desktop owner link from the terminal.",
    );
    return;
  }
  if (error?.status === 423) {
    paused = true;
    controls();
    syncConnection();
    notice(
      "Desktop sync is paused. Resume the daemon to send or capture clips.",
      true,
    );
    return;
  }
  notice(error?.message || fallback, true);
}

let confirmResolver = null;
let confirmReturnFocus = null;
function confirmAction({ title, message, confirmLabel = "Confirm", danger = true }) {
  confirmReturnFocus = document.activeElement;
  $("confirm-title").textContent = title;
  $("confirm-message").textContent = message;
  $("confirm-accept").textContent = confirmLabel;
  $("confirm-accept").classList.toggle("danger-button", danger);
  $("confirm-backdrop").hidden = false;
  $("confirm-cancel").focus();
  return new Promise((resolve) => {
    confirmResolver = resolve;
  });
}
function settleConfirm(value) {
  if (!confirmResolver) return;
  const resolve = confirmResolver;
  confirmResolver = null;
  $("confirm-backdrop").hidden = true;
  if (confirmReturnFocus && typeof confirmReturnFocus.focus === "function")
    confirmReturnFocus.focus();
  confirmReturnFocus = null;
  resolve(value);
}
$("confirm-cancel").addEventListener("click", () => settleConfirm(false));
$("confirm-accept").addEventListener("click", () => settleConfirm(true));
$("confirm-backdrop").addEventListener("click", (event) => {
  if (event.target === $("confirm-backdrop")) settleConfirm(false);
});
document.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && !$("confirm-backdrop").hidden) {
    event.preventDefault();
    settleConfirm(false);
  }
});

function isProtected(entry) {
  return entry.kind === "protected" || entry.text === null;
}

function formatTime(millis) {
  if (typeof millis !== "number" || !Number.isFinite(millis))
    return "Time not recorded";
  const date = new Date(millis);
  if (Number.isNaN(date.getTime())) return "Time not recorded";
  return date.toLocaleString([], {
    month: "short",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit",
  });
}

function retentionSummary(days) {
  return typeof days === "number" && days > 0
    ? `Kept for ${days} days`
    : "Kept until you delete it";
}
function retentionNote(days) {
  return typeof days === "number" && days > 0
    ? `History is stored locally in plaintext and kept for ${days} days.`
    : "History is stored locally in plaintext and kept until you delete it.";
}

function badgeFor(kind) {
  const badge = document.createElement("span");
  badge.className = `badge badge-${kind}`;
  badge.textContent =
    kind === "protected" ? "Protected" : kind === "code" ? "Code" : "Text";
  return badge;
}

function emptyListItem(message) {
  const item = document.createElement("li");
  item.className = "empty-list";
  item.textContent = message;
  return item;
}

function renderRecent(entries) {
  const list = $("overview-recent-list");
  list.replaceChildren();
  if (!entries.length) {
    list.append(
      emptyListItem(
        "No clips yet. Copy something on this desktop or send from a trusted device.",
      ),
    );
    return;
  }
  for (const entry of entries) {
    const item = document.createElement("li");
    item.className = "clip-row";
    const meta = document.createElement("div");
    meta.className = "clip-meta";
    const source = document.createElement("span");
    source.className = "clip-source";
    source.textContent = entry.sourceLabel || "Paired device";
    const time = document.createElement("span");
    time.className = "clip-time";
    time.textContent = formatTime(entry.sentAtMillis);
    meta.append(badgeFor(entry.kind), source, time);
    const preview = document.createElement("p");
    preview.className = "clip-preview";
    if (isProtected(entry)) {
      preview.classList.add("protected");
      preview.textContent = "Protected clip · preview hidden";
    } else {
      preview.textContent = entry.text || "";
    }
    item.append(meta, preview);
    list.append(item);
  }
}

function renderOverviewDevices(devices) {
  const list = $("overview-device-list");
  list.replaceChildren();
  if (!devices.length) {
    list.append(
      emptyListItem(
        "No trusted devices yet. Pair a phone or computer from its Devices screen.",
      ),
    );
    return;
  }
  for (const device of devices.slice(0, 4)) {
    const item = document.createElement("li");
    item.className = "compact-device";
    const dot = document.createElement("span");
    dot.className = device.online ? "device-dot online" : "device-dot";
    dot.setAttribute("aria-hidden", "true");
    const name = document.createElement("strong");
    name.textContent = device.label || "Paired device";
    const state = document.createElement("span");
    state.className = device.online ? "device-state online" : "device-state";
    state.textContent = device.online ? "Online" : "Offline";
    item.append(dot, name, state);
    list.append(item);
  }
}

async function loadOverview() {
  const data = await api("/api/overview");
  paused = !!data.paused;
  $("overview-trusted-count").textContent = String(data.trustedCount ?? 0);
  $("overview-connected-count").textContent = String(data.connectedCount ?? 0);
  $("overview-history-count").textContent = String(data.historyCount ?? 0);
  $("overview-retention-summary").textContent = retentionSummary(
    data.historyRetentionDays,
  );
  $("overview-sensitive-state").textContent = data.syncSensitive ? "On" : "Off";
  const pill = $("overview-sync-pill");
  pill.textContent = paused ? "Paused" : "Active";
  pill.classList.toggle("paused", paused);
  $("hero-title").textContent = paused
    ? "Sync is taking a break."
    : "Ready for what you copy.";
  $("hero-copy").textContent = paused
    ? "Sending, receiving, and capturing the desktop clipboard are blocked until you resume the daemon."
    : "Send, receive, and review shared text between this desktop and the devices you trust.";
  renderRecent(Array.isArray(data.recent) ? data.recent : []);
  renderOverviewDevices(Array.isArray(data.devices) ? data.devices : []);
  controls();
  syncConnection();
}

async function deleteHistoryEntry(entry) {
  const confirmed = await confirmAction({
    title: "Delete this clip?",
    message:
      "Remove this saved clip from desktop history? This cannot be undone.",
    confirmLabel: "Delete clip",
  });
  if (!confirmed) return;
  try {
    await api("/api/history/delete", {
      method: "POST",
      body: { id: entry.id },
    });
    notice("Saved clip deleted.");
    await Promise.all([loadHistory(), loadOverview()]);
  } catch (error) {
    handleOwnerError(error);
  }
}

function renderHistory() {
  for (const chip of document.querySelectorAll("[data-history-filter]")) {
    const active = chip.dataset.historyFilter === historyFilter;
    chip.classList.toggle("active", active);
    chip.setAttribute("aria-pressed", String(active));
  }
  const list = $("history-list");
  list.replaceChildren();
  $("clear-history-button").disabled = !owner || !historyEntries.length;
  $("history-retention-note").textContent = retentionNote(
    historyRetentionDays,
  );
  const query = historyQuery.trim().toLowerCase();
  const matches = historyEntries.filter((entry) => {
    const matchesFilter =
      historyFilter === "all" ||
      (historyFilter === "protected"
        ? isProtected(entry)
        : entry.kind === historyFilter);
    if (!matchesFilter) return false;
    if (!query) return true;
    if (isProtected(entry)) return false;
    return String(entry.text ?? "")
      .toLowerCase()
      .includes(query);
  });
  if (!matches.length) {
    const message = !historyEntries.length
      ? "No saved clips yet. Copy on the desktop or send from a trusted device."
      : query
        ? "No non-sensitive clips match your search. Protected clips are never searched."
        : "No clips match this filter.";
    list.append(emptyListItem(message));
    return;
  }
  for (const entry of matches) {
    const item = document.createElement("li");
    item.className = "history-item";
    const top = document.createElement("div");
    top.className = "history-top";
    const meta = document.createElement("div");
    meta.className = "clip-meta";
    const source = document.createElement("span");
    source.className = "clip-source";
    source.textContent = entry.sourceLabel || "Paired device";
    const time = document.createElement("span");
    time.className = "clip-time";
    time.textContent = formatTime(entry.sentAtMillis);
    meta.append(badgeFor(entry.kind), source, time);
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "text-button danger-text";
    remove.textContent = "Delete";
    remove.setAttribute(
      "aria-label",
      `Delete saved clip from ${entry.sourceLabel || "device"}`,
    );
    remove.addEventListener("click", () => deleteHistoryEntry(entry));
    top.append(meta, remove);
    const text = document.createElement("p");
    if (isProtected(entry)) {
      text.className = "history-text protected";
      text.textContent = "Protected clip · preview hidden";
    } else {
      text.className =
        entry.kind === "code"
          ? "history-text code-text"
          : "history-text";
      text.textContent = entry.text || "";
    }
    item.append(top, text);
    list.append(item);
  }
}

async function loadHistory() {
  const data = await api("/api/history");
  historyEntries = Array.isArray(data.entries) ? data.entries : [];
  historyRetentionDays = data.retentionDays;
  renderHistory();
}

function renderTrustedDevices(devices) {
  const list = $("trusted-device-list");
  list.replaceChildren();
  if (!devices.length) {
    list.append(
      emptyListItem(
        "No paired devices yet. Pair a phone or computer from its Devices screen.",
      ),
    );
    return;
  }
  for (const device of devices) {
    const item = document.createElement("li");
    item.className = "device-item";
    const description = document.createElement("div");
    description.className = "device-description";
    const name = document.createElement("strong");
    name.className = "device-name";
    name.textContent = device.label || "Paired device";
    const state = document.createElement("span");
    state.className = device.online ? "device-state online" : "device-state";
    state.textContent = device.online ? "Online" : "Offline";
    const detail = document.createElement("small");
    detail.textContent =
      typeof device.lastActivityEpochMillis === "number"
        ? `Last active ${formatTime(device.lastActivityEpochMillis)}`
        : "No recorded activity";
    description.append(name, state, detail);
    const button = document.createElement("button");
    button.type = "button";
    button.className = "secondary";
    button.textContent = "Unpair";
    button.setAttribute(
      "aria-label",
      `Unpair ${device.label || "paired device"}`,
    );
    button.addEventListener("click", async () => {
      const confirmed = await confirmAction({
        title: `Unpair ${device.label || "this device"}?`,
        message:
          "This removes trust for this device. It must pair again before syncing. Clips already on either device are not recalled.",
        confirmLabel: "Unpair device",
      });
      if (!confirmed) return;
      button.disabled = true;
      try {
        await api("/api/devices/revoke", {
          method: "POST",
          body: { id: device.id },
        });
        notice("Trusted device removed.");
        await Promise.all([loadDevices(), loadOverview()]);
      } catch (error) {
        button.disabled = false;
        handleOwnerError(error);
      }
    });
    item.append(description, button);
    list.append(item);
  }
}

async function loadDevices() {
  const data = await api("/api/devices");
  renderTrustedDevices(Array.isArray(data.devices) ? data.devices : []);
}

function renderSettings(data) {
  settingsState = {
    syncSensitive: !!data.syncSensitive,
    historyRetentionDays: data.historyRetentionDays ?? null,
  };
  const toggle = $("sync-sensitive-toggle");
  toggle.checked = settingsState.syncSensitive;
  $("sync-sensitive-state-label").textContent = settingsState.syncSensitive
    ? "On"
    : "Off";
  const select = $("retention-select");
  const value =
    settingsState.historyRetentionDays === null
      ? "forever"
      : String(settingsState.historyRetentionDays);
  if (![...select.options].some((option) => option.value === value)) {
    const option = document.createElement("option");
    option.value = value;
    option.textContent = `${value} days`;
    select.append(option);
  }
  select.value = value;
}

async function loadSettings() {
  renderSettings(await api("/api/settings"));
}

async function loadClients() {
  if (!owner) return;
  const data = await api("/api/clients");
  const list = $("client-list");
  list.replaceChildren();
  if (!data.clients.length) {
    list.append(
      emptyListItem(
        "Just you, for now. Create an invite to connect your phone.",
      ),
    );
  }
  for (const client of data.clients) {
    const item = document.createElement("li");
    const description = document.createElement("div");
    const name = document.createElement("span");
    name.textContent = client.label;
    const expires = document.createElement("small");
    expires.textContent = `Access expires ${new Date(client.expiresAt).toLocaleString()}`;
    description.append(name, expires);
    const revoke = document.createElement("button");
    revoke.type = "button";
    revoke.className = "secondary";
    revoke.textContent = "Revoke access";
    revoke.setAttribute("aria-label", `Revoke access for ${client.label}`);
    revoke.addEventListener("click", async () => {
      revoke.disabled = true;
      try {
        await api("/api/revoke", { method: "POST", body: { id: client.id } });
        await loadClients();
        notice("Browser access revoked.");
      } catch (error) {
        notice(error.message, true);
        revoke.disabled = false;
      }
    });
    item.append(description, revoke);
    list.append(item);
  }
}

async function loadOwnerPage(page) {
  if (page === "overview") await loadOverview();
  else if (page === "clipboard") await loadHistory();
  else if (page === "devices") await Promise.all([loadDevices(), loadClients()]);
  else if (page === "settings") await loadSettings();
}

async function refreshOwnerPage() {
  if (ownerPage === "overview") await loadOverview();
  else if (ownerPage === "clipboard") await loadHistory();
  else if (ownerPage === "devices") await Promise.all([loadDevices(), loadClients()]);
}

function showOwnerPage(page, { forceReload = false } = {}) {
  const allowed = ["overview", "clipboard", "devices", "settings"];
  ownerPage = allowed.includes(page) ? page : "overview";
  for (const section of document.querySelectorAll(".owner-page"))
    section.hidden = section.dataset.page !== ownerPage;
  for (const button of document.querySelectorAll("[data-owner-page]")) {
    const active = button.dataset.ownerPage === ownerPage;
    const isNavigation = Boolean(
      button.closest(".side-nav, #owner-bottom-nav"),
    );
    if (!isNavigation) continue;
    button.classList.toggle("active", active);
    if (active) button.setAttribute("aria-current", "page");
    else button.removeAttribute("aria-current");
  }
  if (forceReload || owner) {
    loadOwnerPage(ownerPage).catch((error) => {
      if (error?.status === 401) handleOwnerError(error);
      else if (owner) notice(error?.message || "Could not load this page.", true);
    });
  }
}

for (const button of document.querySelectorAll("[data-owner-page]"))
  button.addEventListener("click", () => {
    if (owner) showOwnerPage(button.dataset.ownerPage);
  });

function showSession(session) {
  const nextMode = session.owner ? "owner" : "browser";
  const changed = mode !== nextMode;
  authenticated = true;
  owner = !!session.owner;
  paused = !!session.paused;
  remoteOrigin = !!session.remoteOrigin;
  mode = nextMode;
  if (owner) {
    document.body.classList.add("owner-mode");
    $("paired-topbar").hidden = true;
    $("paired-main").hidden = true;
    $("owner-sidebar").hidden = false;
    $("owner-main").hidden = false;
    $("connect-panel").hidden = true;
    $("workspace").hidden = true;
    $("https-help").hidden = remoteOrigin;
    $("create-invite-button").disabled = !remoteOrigin;
    $("download-ca-button").disabled = !remoteOrigin;
    $("owner-sidebar-detail").textContent = paused
      ? "Synchronization paused"
      : "Private local owner session";
    syncConnection();
    controls();
    if (changed) showOwnerPage(ownerPage, { forceReload: true });
  } else {
    document.body.classList.remove("owner-mode");
    $("owner-sidebar").hidden = true;
    $("owner-main").hidden = true;
    $("paired-topbar").hidden = false;
    $("paired-main").hidden = false;
    $("connect-panel").hidden = true;
    $("workspace").hidden = false;
    $("session-label").textContent = `${session.label} · session expires within 7 days`;
    syncConnection();
    controls();
  }
  return changed;
}

function clearSession(message) {
  authenticated = false;
  owner = false;
  mode = "none";
  ownerToken = "";
  document.body.classList.remove("owner-mode");
  $("owner-sidebar").hidden = true;
  $("owner-main").hidden = true;
  $("paired-topbar").hidden = false;
  $("paired-main").hidden = false;
  $("workspace").hidden = true;
  $("connect-panel").hidden = false;
  $("received").value = "";
  $("received-at").textContent = "Waiting for shared text";
  $("draft").value = "";
  $("owner-draft").value = "";
  $("invite-code").value = "";
  $("invite-link").value = "";
  $("invite-qr").removeAttribute("src");
  $("invite-panel").hidden = true;
  $("history-search").value = "";
  historyEntries = [];
  historyFilter = "all";
  historyQuery = "";
  for (const id of [
    "overview-recent-list",
    "overview-device-list",
    "history-list",
    "trusted-device-list",
    "client-list",
  ])
    $(id)?.replaceChildren();
  connection("Not connected");
  controls();
  notice(message);
}

function showClip(clip) {
  if (clip.revision === hiddenRevision) return;
  if (clip.revision !== revision) {
    revision = clip.revision;
    $("received").value = clip.text === null ? "" : clip.text;
    $("received-at").textContent =
      clip.text === null
        ? "Waiting for shared text"
        : `Received ${new Date().toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })}`;
  }
  controls();
}

async function refresh() {
  if (!authenticated || document.hidden || refreshing) return;
  refreshing = true;
  try {
    const changed = showSession(await api("/api/session"));
    if (owner) {
      if (!changed && ownerPage !== "settings") await refreshOwnerPage();
    } else if (!paused && $("live-view").checked) {
      showClip(await api("/api/clipboard"));
    }
  } catch (error) {
    if (error.status === 401)
      clearSession(
        owner
          ? "Owner session ended. Reopen the current desktop owner link from the terminal."
          : "Access expired or was revoked. Ask the desktop for a new invite.",
      );
    else if (error.status === 423) {
      paused = true;
      controls();
      syncConnection();
      connection("Desktop paused", "paused");
    } else connection("Desktop unavailable", "offline");
  } finally {
    refreshing = false;
  }
}

$("connect-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const button = $("connect-button");
  button.disabled = true;
  try {
    let invite = $("invite-code").value.trim();
    if (invite.includes("://")) {
      const url = new URL(invite);
      if (url.origin !== location.origin)
        throw new Error(
          "Open this invite on its original desktop HTTPS address.",
        );
      invite = new URLSearchParams(url.hash.slice(1)).get("invite") || "";
    }
    ownerToken = "";
    await api("/api/pair", {
      method: "POST",
      body: { invite, label: $("browser-name").value.trim() },
    });
    $("invite-code").value = "";
    showSession(await api("/api/session"));
    notice(
      "Connected. Review text before sending; copy received text with the Copy button.",
    );
    await refresh();
  } catch (error) {
    notice(error.message, true);
  } finally {
    button.disabled = false;
  }
});

$("draft").addEventListener("input", controls);
$("draft").addEventListener("keydown", (event) => {
  if (
    (event.ctrlKey || event.metaKey) &&
    event.key === "Enter" &&
    !$("send-button").disabled
  )
    $("send-button").click();
});
$("paste-button").addEventListener("click", async () => {
  try {
    if (!window.isSecureContext || !navigator.clipboard?.readText)
      throw new Error("Clipboard read is unavailable.");
    $("draft").value = await navigator.clipboard.readText();
    controls();
    notice("Pasted locally. Review the text, then choose Send text.");
  } catch (_) {
    $("draft").focus();
    notice(
      "Clipboard read was unavailable or denied. Paste manually into the text field (long-press or Ctrl/Cmd+V).",
      true,
    );
  }
});
$("send-button").addEventListener("click", async () => {
  sending = true;
  controls();
  try {
    const text = $("draft").value;
    if (new TextEncoder().encode(JSON.stringify({ text })).length > 1000000)
      throw new Error(
        "Text is too large. Use less than 1 MB including encoding.",
      );
    showClip(await api("/api/clipboard", { method: "POST", body: { text } }));
    notice("Sent to your desktop.");
  } catch (error) {
    notice(
      error.message ||
        "Could not reach your desktop. Your draft is still here.",
      true,
    );
  } finally {
    sending = false;
    controls();
  }
});

$("owner-draft").addEventListener("input", controls);
$("owner-draft").addEventListener("keydown", (event) => {
  if (
    (event.ctrlKey || event.metaKey) &&
    event.key === "Enter" &&
    !$("owner-send-button").disabled
  )
    $("owner-send-button").click();
});
$("owner-paste-button").addEventListener("click", async () => {
  try {
    if (!window.isSecureContext || !navigator.clipboard?.readText)
      throw new Error("Clipboard read is unavailable.");
    $("owner-draft").value = await navigator.clipboard.readText();
    controls();
    notice("Pasted into the draft. Review it, then choose Send clip.");
  } catch (_) {
    $("owner-draft").focus();
    notice(
      "Clipboard read was unavailable or denied. Paste manually into the text field (Ctrl/Cmd+V).",
      true,
    );
  }
});
$("owner-send-button").addEventListener("click", async () => {
  if (ownerSending) return;
  ownerSending = true;
  controls();
  try {
    const text = $("owner-draft").value;
    if (new TextEncoder().encode(JSON.stringify({ text })).length > 1000000)
      throw new Error(
        "Text is too large. Use less than 1 MB including encoding.",
      );
    await api("/api/clipboard", { method: "POST", body: { text } });
    notice("Sent to this desktop and connected trusted devices.");
    await Promise.all([loadHistory(), loadOverview()]).catch(() => {});
  } catch (error) {
    handleOwnerError(
      error,
      "Could not send the clip. Your draft is still here.",
    );
  } finally {
    ownerSending = false;
    controls();
  }
});

async function copyField(field, success) {
  try {
    if (!navigator.clipboard?.writeText || !window.isSecureContext)
      throw new Error("unavailable");
    await navigator.clipboard.writeText(field.value);
    notice(success);
  } catch (_) {
    field.focus();
    field.select();
    field.setSelectionRange(0, field.value.length);
    notice(
      "Automatic copy was unavailable or denied. The text is selected: copy it manually (long-press or Ctrl/Cmd+C).",
      true,
    );
  }
}
$("copy-button").addEventListener("click", () =>
  copyField($("received"), "Copied to this device."),
);
$("copy-invite-button").addEventListener("click", () =>
  copyField(
    $("invite-link"),
    "Invite copied. Share it only with a device you control.",
  ),
);
$("clear-button").addEventListener("click", () => {
  hiddenRevision = revision;
  $("received").value = "";
  $("received-at").textContent = "View cleared; waiting for new text";
  controls();
});
$("live-view").addEventListener("change", refresh);

$("capture-button").addEventListener("click", async () => {
  try {
    await api("/api/capture", { method: "POST", body: {} });
    notice("Current desktop clipboard shared explicitly.");
    await Promise.all([loadHistory(), loadOverview()]).catch(() => {});
  } catch (error) {
    handleOwnerError(error);
  }
});

$("history-search").addEventListener("input", () => {
  historyQuery = $("history-search").value;
  renderHistory();
});
for (const chip of document.querySelectorAll("[data-history-filter]"))
  chip.addEventListener("click", () => {
    historyFilter = chip.dataset.historyFilter;
    renderHistory();
  });
$("clear-history-button").addEventListener("click", async () => {
  if (!historyEntries.length) return;
  const confirmed = await confirmAction({
    title: "Clear all history?",
    message: `Remove all ${historyEntries.length} saved clip(s) from desktop history? This cannot be undone.`,
    confirmLabel: "Clear history",
  });
  if (!confirmed) return;
  try {
    const result = await api("/api/history/clear", {
      method: "POST",
      body: {},
    });
    notice(`Cleared ${result.cleared ?? "saved"} history item(s).`);
    await Promise.all([loadHistory(), loadOverview()]);
  } catch (error) {
    handleOwnerError(error);
  }
});

$("refresh-devices-button").addEventListener("click", () =>
  Promise.all([loadDevices(), loadOverview()]).catch(handleOwnerError),
);
$("retention-save-button").addEventListener("click", async () => {
  const raw = $("retention-select").value;
  const days = raw === "forever" ? null : Number(raw);
  if (days !== null && (!Number.isInteger(days) || days <= 0)) {
    notice("Retention must be a positive number of days or Forever.", true);
    return;
  }
  const button = $("retention-save-button");
  button.disabled = true;
  try {
    const data = await api("/api/settings/retention", {
      method: "POST",
      body: { days },
    });
    renderSettings(data);
    $("history-retention-note").textContent = retentionNote(
      data.historyRetentionDays,
    );
    notice(
      days === null
        ? "History will be kept until you delete it."
        : `History retention set to ${days} days. Older clips were pruned.`,
    );
  } catch (error) {
    handleOwnerError(error);
  } finally {
    button.disabled = false;
  }
});
$("sync-sensitive-toggle").addEventListener("change", async (event) => {
  const toggle = event.target;
  const desired = toggle.checked;
  if (desired) {
    const confirmed = await confirmAction({
      title: "Sync sensitive clips?",
      message:
        "Turning this on allows clips marked sensitive — such as passwords and one-time codes — to sync to every paired device. Continue only if you trust every device in your circle.",
      confirmLabel: "Turn on sensitive sync",
    });
    if (!confirmed) {
      toggle.checked = false;
      return;
    }
  }
  toggle.disabled = true;
  try {
    const data = await api("/api/settings/sensitive", {
      method: "POST",
      body: { enabled: desired },
    });
    renderSettings(data);
    notice(
      settingsState.syncSensitive
        ? "Sensitive clip sync is on for paired devices."
        : "Sensitive clip sync is off. Protected clips stay on this device.",
    );
    await loadOverview().catch(() => {});
  } catch (error) {
    toggle.checked = settingsState.syncSensitive;
    $("sync-sensitive-state-label").textContent = settingsState.syncSensitive
      ? "On"
      : "Off";
    handleOwnerError(error);
  } finally {
    toggle.disabled = false;
  }
});

$("create-invite-button").addEventListener("click", async () => {
  $("create-invite-button").disabled = true;
  try {
    const invite = await api("/api/invite", { method: "POST", body: {} });
    $("invite-link").value = invite.url;
    if (invite.qr) $("invite-qr").src = invite.qr;
    else $("invite-qr").removeAttribute("src");
    $("invite-panel").hidden = false;
    inviteExpires = Date.now() + invite.expiresInSeconds * 1000;
    notice(
      "Invite created. It can connect one browser. Creating another invite invalidates this one.",
    );
  } catch (error) {
    notice(error.message, true);
  } finally {
    $("create-invite-button").disabled = !remoteOrigin;
  }
});
$("download-ca-button").addEventListener("click", async () => {
  try {
    const blob = await api("/api/ca", { raw: true });
    const url = URL.createObjectURL(blob);
    const link = document.createElement("a");
    link.href = url;
    link.download = "qlipbod-browser-ca.crt";
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    notice(
      "Public CA downloaded. Transfer securely and verify its desktop fingerprint before trusting it on your phone.",
    );
  } catch (error) {
    notice(error.message, true);
  }
});
$("refresh-clients-button").addEventListener("click", () =>
  loadClients().catch((error) => notice(error.message, true)),
);
$("disconnect-button").addEventListener("click", async () => {
  try {
    await api("/api/logout", { method: "POST", body: {} });
    clearSession("Disconnected. This tab no longer has clipboard access.");
  } catch (error) {
    notice(
      "Could not revoke access while the desktop is offline. Revoke this browser from the desktop when it is reachable.",
      true,
    );
  }
});

document.addEventListener("visibilitychange", refresh);
setInterval(refresh, 2500);
setInterval(() => {
  if (!inviteExpires || $("invite-panel").hidden) return;
  const seconds = Math.max(0, Math.ceil((inviteExpires - Date.now()) / 1000));
  $("invite-expiry").textContent = seconds
    ? `Expires in ${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")} · single use`
    : "Invite expired. Create another one.";
  if (!seconds) {
    $("invite-qr").removeAttribute("src");
    $("invite-link").value = "";
  }
}, 1000);

(async () => {
  try {
    const session = await api("/api/session");
    const changed = showSession(session);
    if (owner) {
      if (!changed) await refreshOwnerPage();
    } else await refresh();
  } catch (error) {
    connection("Not connected");
    if (ownerToken)
      notice(
        "This private owner link is invalid or the desktop restarted. Reopen the current owner link from the terminal.",
        true,
      );
    else if (fragment.has("invite"))
      notice("Invite ready. Name this browser and tap Connect browser.");
    else if (error.status !== 401)
      notice(
        "Desktop is unavailable. Reopen its local address when it is running.",
        true,
      );
  }
  controls();
})();
