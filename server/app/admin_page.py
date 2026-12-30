"""Single static admin dashboard page served at GET /admin.

The page itself is public and contains no data; every API it calls
(/api/admin/overview, /api/admin/login-events, /api/admin/crash-reports)
stays locked behind the X-Admin-Token header and returns 404 when
LINKORA_ADMIN_TOKEN is unset, which the page surfaces as a message.
The token is kept in sessionStorage only (gone when the tab closes),
never in localStorage or a cookie. No external assets. All server data is
rendered via textContent so attacker-controlled strings (emails, device
names, crash stack traces) cannot inject HTML.
"""

ADMIN_HTML = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Linkora Admin</title>
<style>
  body { font-family: system-ui, sans-serif; margin: 2rem auto; max-width: 1100px;
         padding: 0 1rem; color: #1c1c22; background: #fafafa; }
  h1 { font-size: 1.4rem; } h2 { font-size: 1.05rem; margin-top: 2rem; }
  .row { display: flex; gap: .5rem; flex-wrap: wrap; align-items: center; }
  input { padding: .5rem; min-width: 320px; border: 1px solid #bbb; border-radius: 6px; }
  button { padding: .5rem 1rem; border: 0; border-radius: 6px; background: #d92b4f;
           color: #fff; cursor: pointer; }
  button.secondary { background: #444; }
  .cards { display: flex; gap: 1rem; flex-wrap: wrap; margin-top: 1rem; }
  .card { background: #fff; border: 1px solid #e3e3e8; border-radius: 10px;
          padding: 1rem 1.25rem; min-width: 150px; }
  .card b { display: block; font-size: 1.6rem; }
  table { width: 100%; border-collapse: collapse; background: #fff; font-size: .85rem; }
  th, td { text-align: left; padding: .45rem .6rem; border-bottom: 1px solid #eee;
           vertical-align: top; }
  td.stack { white-space: pre-wrap; word-break: break-word; font-family: monospace;
             font-size: .72rem; max-width: 480px; }
  #status { margin-top: 1rem; color: #b00020; }
  .muted { color: #666; font-size: .85rem; }
</style>
</head>
<body>
<h1>Linkora Admin</h1>
<p class="muted">Enter the admin token (LINKORA_ADMIN_TOKEN). It is stored only
in this tab's session storage and sent as the X-Admin-Token header.</p>
<div class="row">
  <input id="token" type="password" placeholder="Admin token" autocomplete="off">
  <button id="load">Load dashboard</button>
  <button id="forget" class="secondary">Forget token</button>
</div>
<div id="status"></div>
<div id="cards" class="cards"></div>
<h2>Recent login events</h2>
<div id="logins"></div>
<h2>Recent crash reports</h2>
<div id="crashes"></div>
<script>
"use strict";
const $ = (id) => document.getElementById(id);
const saved = sessionStorage.getItem("linkora_admin_token");
if (saved) { $("token").value = saved; }

function el(tag, text, cls) {
  const node = document.createElement(tag);
  if (text !== undefined && text !== null) node.textContent = String(text);
  if (cls) node.className = cls;
  return node;
}
function fmtTime(ts) {
  return ts ? new Date(ts * 1000).toLocaleString() : "";
}
function renderTable(container, headers, rows) {
  container.textContent = "";
  if (!rows.length) { container.appendChild(el("p", "Nothing yet.", "muted")); return; }
  const table = el("table");
  const head = el("tr");
  headers.forEach((h) => head.appendChild(el("th", h)));
  table.appendChild(head);
  rows.forEach((cells) => {
    const tr = el("tr");
    cells.forEach((c) => {
      const td = el("td", c && c.text !== undefined ? c.text : c,
                    c && c.cls ? c.cls : null);
      tr.appendChild(td);
    });
    table.appendChild(tr);
  });
  container.appendChild(table);
}
async function fetchJson(path, token) {
  const res = await fetch(path, { headers: { "X-Admin-Token": token } });
  if (res.status === 404) {
    throw new Error("Admin API is not configured on this server " +
      "(LINKORA_ADMIN_TOKEN is unset), so the admin endpoints return 404.");
  }
  if (res.status === 401) throw new Error("That admin token was rejected.");
  if (!res.ok) throw new Error("Request failed (" + res.status + ").");
  return res.json();
}
async function load() {
  const token = $("token").value.trim();
  $("status").textContent = "";
  if (!token) { $("status").textContent = "Enter the admin token first."; return; }
  sessionStorage.setItem("linkora_admin_token", token);
  try {
    const [overview, logins, crashes] = await Promise.all([
      fetchJson("/api/admin/overview", token),
      fetchJson("/api/admin/login-events?limit=50", token),
      fetchJson("/api/admin/crash-reports?limit=50", token),
    ]);
    const cards = $("cards");
    cards.textContent = "";
    [["Total users", overview.total_users],
     ["Verified users", overview.verified_users],
     ["Active sessions / devices", overview.active_sessions],
     ["Logins (24h)", overview.logins_last_24h],
     ["Crash reports", overview.total_crash_reports]].forEach(([label, value]) => {
      const card = el("div", null, "card");
      card.appendChild(el("b", value ?? "-"));
      card.appendChild(el("span", label, "muted"));
      cards.appendChild(card);
    });
    renderTable($("logins"),
      ["Time", "Event", "Email", "Device", "IP", "User agent"],
      (logins.events || []).map((e) => [fmtTime(e.created_at), e.event, e.email,
        e.device_name || "", e.ip || "", e.user_agent || ""]));
    renderTable($("crashes"),
      ["Time", "App", "Android", "Device", "Message", "Stack trace"],
      (crashes.crash_reports || []).map((c) => [fmtTime(c.created_at),
        c.app_version, c.android_version || "", c.device_model || "",
        c.message || "", { text: c.stack_trace || "", cls: "stack" }]));
  } catch (err) {
    $("status").textContent = err.message;
  }
}
$("load").addEventListener("click", load);
$("forget").addEventListener("click", () => {
  sessionStorage.removeItem("linkora_admin_token");
  $("token").value = "";
});
if (saved) load();
</script>
</body>
</html>
"""
