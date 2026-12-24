"use strict";

const $ = (id) => document.getElementById(id);

const themeSelect = $("theme-select");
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
  if (themeSelect) themeSelect.value = theme;
  try {
    localStorage.setItem("qlipbod-theme", theme);
  } catch (_) {
    // The UI still works when browser storage is unavailable.
  }
}
applyTheme(readThemePreference());
themeSelect?.addEventListener("change", () => applyTheme(themeSelect.value));
const fragment = new URLSearchParams(location.hash.slice(1));
let ownerToken = fragment.get("owner") || "";
let authenticated = false;
let owner = false;
let paused = false;
let refreshing = false;
let sending = false;
let revision = null;
let hiddenRevision = null;
let inviteExpires = 0;
history.replaceState(null, "", location.pathname);
if (fragment.has("invite")) $("invite-code").value = fragment.get("invite");

function notice(message, error = false) {
  $("notice").textContent = message;
  $("notice").classList.toggle("error", error);
  $("notice").hidden = !message;
}

function connection(text, state = "") {
  $("connection").textContent = text;
  $("connection").className = `status ${state}`;
}

function controls() {
  $("send-button").disabled =
    !authenticated || paused || sending || !$("draft").value.length;
  $("paste-button").disabled = !authenticated || paused;
  $("copy-button").disabled =
    !authenticated || paused || !$("received").value.length;
  $("capture-button").disabled = paused;
  $("paused-banner").hidden = !paused;
  const size = new TextEncoder().encode($("draft").value).length;
  $("draft-size").textContent =
    size < 1024 ? `${size} bytes` : `${(size / 1024).toFixed(1)} KB`;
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

function showSession(session) {
  authenticated = true;
  owner = session.owner;
  paused = session.paused;
  $("connect-panel").hidden = true;
  $("workspace").hidden = false;
  $("owner-panel").hidden = !owner;
  $("https-help").hidden = !!session.remoteOrigin;
  $("create-invite-button").disabled = !session.remoteOrigin;
  $("download-ca-button").disabled = !session.remoteOrigin;
  $("session-label").textContent = owner
    ? "Private owner controls · this tab only"
    : `${session.label} · session expires within 7 days`;
  connection(
    paused ? "Desktop paused" : "Connected locally",
    paused ? "paused" : "connected",
  );
  controls();
}

function clearSession(message) {
  authenticated = false;
  ownerToken = "";
  owner = false;
  $("workspace").hidden = true;
  $("owner-panel").hidden = true;
  $("connect-panel").hidden = false;
  $("received").value = "";
  $("draft").value = "";
  $("invite-code").value = "";
  $("invite-link").value = "";
  $("invite-qr").removeAttribute("src");
  $("invite-panel").hidden = true;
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
    showSession(await api("/api/session"));
    if (!paused && $("live-view").checked)
      showClip(await api("/api/clipboard"));
  } catch (error) {
    if (error.status === 401)
      clearSession(
        "Access expired or was revoked. Ask the desktop for a new invite.",
      );
    else if (error.status === 423) {
      paused = true;
      controls();
      connection("Desktop paused", "paused");
    } else connection("Desktop unavailable", "offline");
  } finally {
    refreshing = false;
  }
}

async function loadClients() {
  if (!owner) return;
  const data = await api("/api/clients");
  $("client-list").replaceChildren();
  if (!data.clients.length) {
    const empty = document.createElement("li");
    empty.className = "empty-list";
    empty.textContent =
      "Just you, for now. Create an invite to connect your phone.";
    $("client-list").append(empty);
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
    $("client-list").append(item);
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
    hiddenRevision = null;
    showClip(await api("/api/capture", { method: "POST", body: {} }));
    notice("Desktop clipboard shared explicitly.");
  } catch (error) {
    notice(error.message, true);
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
    $("create-invite-button").disabled = false;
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
    showSession(await api("/api/session"));
    if (owner) await loadClients();
    await refresh();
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
