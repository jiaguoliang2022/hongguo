<?php
declare(strict_types=1);
date_default_timezone_set('Asia/Shanghai');
?>
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="theme-color" content="#111318">
<title>唐三果推送台</title>
<style>
:root{--bg:#0f1115;--card:#171a21;--card2:#1d212a;--line:#2a2f3a;--text:#f4f6fb;--muted:#9aa4b2;--accent:#ff5a3c;--accent2:#ff8a3d;--ok:#3ddc97;--warn:#ffcc66;--danger:#ff6b6b}
*{box-sizing:border-box}
html,body{margin:0;background:var(--bg);color:var(--text);font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif}
body{padding:env(safe-area-inset-top) 0 env(safe-area-inset-bottom)}
.wrap{max-width:820px;margin:0 auto;padding:14px 14px 90px}
.login{max-width:420px;margin:12vh auto;padding:22px;background:var(--card);border:1px solid var(--line);border-radius:18px}
.login h1{font-size:22px;margin:0 0 6px}
.login p{color:var(--muted);font-size:13px;line-height:1.6;margin:0 0 18px}
input,textarea,select,button{font:inherit}
input,textarea,select{width:100%;background:#0b0d11;border:1px solid var(--line);color:var(--text);border-radius:12px;padding:11px 12px;outline:none}
input:focus,textarea:focus,select:focus{border-color:var(--accent)}
textarea{resize:vertical;min-height:88px;line-height:1.6}
button{border:0;border-radius:12px;padding:11px 16px;background:var(--card2);color:var(--text);font-weight:600}
button.primary{background:linear-gradient(135deg,var(--accent),var(--accent2));color:#fff}
button.ghost{background:transparent;border:1px solid var(--line);color:var(--muted)}
button.danger{background:#32191b;color:#ff9b9b}
button:disabled{opacity:.45}
h1{font-size:24px;margin:0}
h2{font-size:16px;margin:0 0 10px}
h3{font-size:14px;margin:0 0 8px}
p,small{line-height:1.55}
.top{display:flex;align-items:center;justify-content:space-between;gap:12px;margin:4px 0 14px}
.top .sub{color:var(--muted);font-size:12px;margin-top:4px}
.tabs{display:flex;gap:8px;overflow:auto;padding:2px 0 10px;position:sticky;top:0;background:linear-gradient(var(--bg) 75%,transparent);z-index:5}
.tabs button{white-space:nowrap;padding:9px 14px;border-radius:999px;background:var(--card);color:var(--muted)}
.tabs button.on{background:var(--accent);color:#fff}
.card{background:var(--card);border:1px solid var(--line);border-radius:16px;padding:14px;margin:0 0 12px}
.row{display:flex;gap:10px;flex-wrap:wrap}
.row>*{flex:1;min-width:140px}
label{display:block;color:var(--muted);font-size:12px;margin:10px 0 5px}
.kv{display:flex;justify-content:space-between;gap:12px;padding:7px 0;border-bottom:1px dashed var(--line);font-size:13px}
.kv:last-child{border:0}
.kv span{color:var(--muted)}
.pill{display:inline-block;padding:3px 8px;border-radius:999px;font-size:11px;background:#202733;color:var(--muted)}
.pill.ok{background:#122b22;color:var(--ok)}
.pill.warn{background:#2e2717;color:var(--warn)}
.mono{font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;font-size:11px;word-break:break-all;color:var(--muted)}
.empty{color:var(--muted);font-size:13px;padding:12px 0}
.toast{position:fixed;left:50%;bottom:24px;transform:translateX(-50%);background:#242a35;color:#fff;padding:11px 16px;border-radius:999px;font-size:13px;opacity:0;pointer-events:none;transition:.2s;z-index:20}
.toast.show{opacity:1}
.hidden{display:none}
.split{display:grid;grid-template-columns:1fr 1fr;gap:10px}
@media(max-width:520px){.split{grid-template-columns:1fr}}
</style>
</head>
<body>
<div class="wrap">
  <div id="login" class="login">
    <h1>唐三果推送台</h1>
    <p>第一次使用输入管理令牌。令牌只保存在本机浏览器，不会上传到别处。</p>
    <label>管理令牌</label>
    <input id="tokenInput" type="password" placeholder="输入管理令牌" autocomplete="off">
    <div style="height:12px"></div>
    <button class="primary" id="loginBtn" style="width:100%">进入</button>
    <p id="loginMsg" style="color:var(--danger);margin:10px 0 0"></p>
  </div>

  <div id="app" class="hidden">
    <div class="top">
      <div>
        <h1>唐三果推送台</h1>
        <div class="sub" id="serverTime">正在连接…</div>
      </div>
      <div class="row" style="flex:0 0 auto">
        <button class="ghost" id="refreshBtn">刷新</button>
        <button class="ghost" id="logoutBtn">退出</button>
      </div>
    </div>

    <div class="tabs">
      <button data-tab="overview" class="on">概览</button>
      <button data-tab="release">发布更新</button>
      <button data-tab="push">推送消息</button>
      <button data-tab="logs">日志</button>
    </div>

    <section id="tab-overview">
      <div class="card" id="currentCard"></div>
      <div class="card">
        <h2>快捷操作</h2>
        <div class="row">
          <button class="primary" onclick="showTab('release')">发布更新</button>
          <button onclick="showTab('push')">发推送</button>
          <button class="ghost" onclick="showTab('logs')">看日志</button>
        </div>
        <p class="empty" id="overviewStat"></p>
      </div>
    </section>

    <section id="tab-release" class="hidden">
      <div class="card">
        <h2>当前稳定版</h2>
        <div id="releaseCurrent"></div>
      </div>
      <div class="card">
        <h2>待发布版本</h2>
        <div id="stagedList"></div>
      </div>
    </section>

    <section id="tab-push" class="hidden">
      <div class="card">
        <h2 id="pushFormTitle">新建推送</h2>
        <label>标题</label>
        <input id="pushTitle" maxlength="60" placeholder="例如：唐三果 4.6.182 已更新">
        <label>内容</label>
        <textarea id="pushBody" maxlength="2000" placeholder="写更新内容或公告内容。换行会原样显示。"></textarea>
        <div class="row">
          <div>
            <label>类型</label>
            <select id="pushType">
              <option value="notice">公告通知</option>
              <option value="update">更新提醒</option>
            </select>
          </div>
          <div>
            <label>对象</label>
            <select id="pushTarget">
              <option value="all">全部设备</option>
              <option value="phone">仅手机</option>
              <option value="tv">仅电视</option>
            </select>
          </div>
        </div>
        <div class="row">
          <div>
            <label>按钮动作</label>
            <select id="pushAction">
              <option value="none">仅“知道了”</option>
              <option value="update">打开更新</option>
              <option value="url">打开链接</option>
            </select>
          </div>
          <div>
            <label>关联版本（可选）</label>
            <input id="pushVersion" placeholder="4.6.182">
          </div>
        </div>
        <label>链接（动作选“打开链接”时填写）</label>
        <input id="pushUrl" placeholder="https://…">
        <div style="height:14px"></div>
        <div class="row">
          <button id="saveDraftBtn">保存草稿</button>
          <button class="primary" id="sendBtn">发送推送</button>
          <button class="ghost" id="resetPushBtn">清空</button>
        </div>
        <p class="empty" id="pushHint"></p>
      </div>
      <div class="card">
        <h2>草稿</h2>
        <div id="draftList"></div>
      </div>
    </section>

    <section id="tab-logs" class="hidden">
      <div class="card">
        <h2>推送日志</h2>
        <div id="pushLogList"></div>
      </div>
      <div class="card">
        <h2>发版日志</h2>
        <div id="releaseLogList"></div>
      </div>
    </section>
  </div>
</div>
<div id="toast" class="toast"></div>

<script>
let token = localStorage.getItem('tg_admin_token') || '';
let state = null;
let editingDraftId = '';
let activeTab = 'overview';

const $ = (id) => document.getElementById(id);
const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const fmtBytes = (n) => {
  n = Number(n || 0);
  if (n >= 1024*1024) return (n/1024/1024).toFixed(2) + ' MB';
  if (n >= 1024) return (n/1024).toFixed(1) + ' KB';
  return n + ' B';
};
const fmtTime = (s) => s ? String(s) : '';

function toast(msg, ms=2200) {
  const t = $('toast'); t.textContent = msg; t.classList.add('show');
  clearTimeout(window.__toast); window.__toast = setTimeout(() => t.classList.remove('show'), ms);
}

async function api(action, data) {
  const r = await fetch('api.php?action=' + encodeURIComponent(action), {
    method: 'POST',
    headers: {'Content-Type': 'application/json', 'X-Admin-Token': token},
    body: JSON.stringify(data || {})
  });
  let j;
  try { j = await r.json(); } catch(e) { throw new Error('服务器返回异常'); }
  if (!r.ok || !j.ok) {
    if (r.status === 401) { showLogin('令牌不正确，请重新输入'); }
    throw new Error(j.error || ('请求失败 ' + r.status));
  }
  return j;
}

function showLogin(msg='') {
  $('app').classList.add('hidden');
  $('login').classList.remove('hidden');
  $('loginMsg').textContent = msg || '';
  setTimeout(() => $('tokenInput').focus(), 200);
}

function showApp() {
  $('login').classList.add('hidden');
  $('app').classList.remove('hidden');
}

function showTab(tab) {
  activeTab = tab;
  for (const b of document.querySelectorAll('.tabs button')) b.classList.toggle('on', b.dataset.tab === tab);
  for (const s of ['overview','release','push','logs']) $('tab-' + s).classList.toggle('hidden', s !== tab);
  window.scrollTo({top:0, behavior:'smooth'});
}

function kv(k, v) {
  return '<div class="kv"><span>' + esc(k) + '</span><b>' + v + '</b></div>';
}

function renderCurrent() {
  const c = state.current || {};
  const apk = c.apk || {};
  const html = c.versionName ? (
    kv('当前稳定版', '<span class="pill ok">' + esc(c.versionName) + '</span>') +
    kv('versionCode', esc(c.versionCode)) +
    kv('APK 大小', esc(fmtBytes(apk.size))) +
    kv('发布时间', esc(c.publishedAt)) +
    '<div class="mono" style="margin-top:8px">' + esc(apk.sha256) + '</div>'
  ) : '<div class="empty">还没有线上版本</div>';
  $('currentCard').innerHTML = '<h2>线上状态</h2>' + html;
  $('releaseCurrent').innerHTML = html;
  $('overviewStat').textContent = '待发布 ' + (state.staged || []).length + ' 个版本 · 草稿 ' + (state.drafts || []).length + ' 条 · 已发送 ' + (state.pushLogs || []).length + ' 条';
}

function renderStaged() {
  const list = state.staged || [];
  if (!list.length) { $('stagedList').innerHTML = '<div class="empty">没有待发布版本。我构建并 stage 后，这里会出现。</div>'; return; }
  $('stagedList').innerHTML = list.map((v, i) => `
    <div class="card" style="background:var(--card2);margin-bottom:10px">
      <div class="row" style="align-items:center">
        <div><h3 style="margin:0">${esc(v.version)} <span class="pill ${v.apkExists ? 'ok' : 'warn'}">${v.apkExists ? 'APK 已就绪' : '缺少 APK'}</span></h3>
        <div class="mono">versionCode ${esc(v.versionCode)} · ${esc(fmtBytes(v.size))}</div></div>
      </div>
      <label>更新日志（会显示在 App 弹窗里）</label>
      <textarea id="notes-${esc(v.version)}" style="min-height:96px">${esc(v.notes)}</textarea>
      <div class="row" style="margin-top:10px">
        <button onclick="saveNotes('${esc(v.version)}')">保存日志</button>
        <button class="primary" ${v.apkExists ? '' : 'disabled'} onclick="promote('${esc(v.version)}')">发布为稳定版</button>
      </div>
    </div>`).join('');
}

function renderDrafts() {
  const list = state.drafts || [];
  if (!list.length) { $('draftList').innerHTML = '<div class="empty">没有草稿</div>'; return; }
  $('draftList').innerHTML = list.map(d => `
    <div class="card" style="background:var(--card2);margin-bottom:10px">
      <div class="row" style="align-items:flex-start">
        <div style="flex:1"><b>${esc(d.title)}</b><div class="mono">${esc(d.type)} · ${esc(d.target)} · ${esc(d.updatedAt || '')}</div></div>
      </div>
      <p style="white-space:pre-wrap;color:var(--muted);font-size:13px;margin:8px 0">${esc(d.body)}</p>
      <div class="row">
        <button onclick="editDraft('${esc(d.id)}')">编辑</button>
        <button class="primary" onclick="sendDraft('${esc(d.id)}')">发送</button>
        <button class="danger" onclick="deleteDraft('${esc(d.id)}')">删除</button>
      </div>
    </div>`).join('');
}

function renderPushLogs() {
  const list = state.pushLogs || [];
  if (!list.length) { $('pushLogList').innerHTML = '<div class="empty">还没有发送记录</div>'; return; }
  $('pushLogList').innerHTML = list.slice(0, 30).map(n => `
    <div class="card" style="background:var(--card2);margin-bottom:10px">
      <div class="row"><div style="flex:1"><b>${esc(n.title)}</b>
      <div class="mono">${esc(n.sentAt)} · ${esc(n.type)} · ${esc(n.target)} · ${n.active ? '在线' : '已下线'}</div></div></div>
      <p style="white-space:pre-wrap;color:var(--muted);font-size:13px;margin:8px 0">${esc(n.body)}</p>
      <div class="row">
        <button onclick="cloneNotice('${esc(n.id)}')">复制为草稿</button>
        ${n.active ? `<button class="danger" onclick="deactivate('${esc(n.id)}')">下线</button>` : ''}
      </div>
    </div>`).join('');
}

function renderReleaseLogs() {
  const list = state.releaseLogs || [];
  if (!list.length) { $('releaseLogList').innerHTML = '<div class="empty">还没有发版记录</div>'; return; }
  $('releaseLogList').innerHTML = list.map(r => `
    <div class="card" style="background:var(--card2);margin-bottom:10px">
      <b>${esc(r.versionName || '')}</b>
      <div class="mono">versionCode ${esc(r.versionCode || '')} · ${esc(r.promotedAt || '')}</div>
      <p style="white-space:pre-wrap;color:var(--muted);font-size:13px;margin:8px 0">${esc((r.notes || '').slice(0, 300))}</p>
    </div>`).join('');
}

function renderAll() {
  $('serverTime').textContent = '服务器时间 ' + (state.serverTime || '');
  renderCurrent(); renderStaged(); renderDrafts(); renderPushLogs(); renderReleaseLogs();
}

async function load() {
  try {
    state = await api('state');
    showApp(); renderAll();
  } catch (e) {
    if (!token) showLogin(); else toast(e.message, 3500);
  }
}

async function saveNotes(version) {
  try {
    const notes = $('notes-' + version).value;
    await api('save_staging_notes', {version, notes});
    toast('更新日志已保存');
    await load();
  } catch (e) { toast(e.message, 3000); }
}

async function promote(version) {
  if (!confirm('确认把 ' + version + ' 发布为稳定版？所有客户端下次检查时会收到更新弹窗。')) return;
  try {
    await api('promote', {version});
    toast('已发布 ' + version);
    await load();
  } catch (e) { toast(e.message, 3500); }
}

function readPushForm() {
  return {
    title: $('pushTitle').value.trim(),
    body: $('pushBody').value.trim(),
    type: $('pushType').value,
    target: $('pushTarget').value,
    action: $('pushAction').value,
    url: $('pushUrl').value.trim(),
    version: $('pushVersion').value.trim(),
  };
}

function fillPushForm(d) {
  $('pushTitle').value = d.title || '';
  $('pushBody').value = d.body || '';
  $('pushType').value = d.type || 'notice';
  $('pushTarget').value = d.target || 'all';
  $('pushAction').value = d.action || 'none';
  $('pushUrl').value = d.url || '';
  $('pushVersion').value = d.version || '';
}

function resetPushForm() {
  editingDraftId = '';
  $('pushFormTitle').textContent = '新建推送';
  fillPushForm({type:'notice', target:'all', action:'none'});
  $('pushHint').textContent = '';
}

async function saveDraft() {
  try {
    const d = readPushForm();
    if (!d.title || !d.body) return toast('标题和内容不能为空');
    const r = await api('save_draft', Object.assign({id: editingDraftId}, d));
    toast(editingDraftId ? '草稿已更新' : '草稿已保存');
    editingDraftId = r.draft.id;
    $('pushFormTitle').textContent = '编辑草稿';
    await load(); fillPushForm(r.draft);
  } catch (e) { toast(e.message, 3000); }
}

async function sendNow() {
  try {
    const d = readPushForm();
    if (!d.title || !d.body) return toast('标题和内容不能为空');
    if (d.action === 'url' && !d.url) return toast('打开链接需要填写链接');
    if (!confirm('确认发送这条推送？客户端下次打开或前台刷新时会弹窗。')) return;
    await api('send', Object.assign({draftId: editingDraftId}, d));
    toast('推送已发送');
    resetPushForm(); await load();
  } catch (e) { toast(e.message, 3500); }
}

function editDraft(id) {
  const d = (state.drafts || []).find(x => x.id === id);
  if (!d) return;
  editingDraftId = id; $('pushFormTitle').textContent = '编辑草稿';
  fillPushForm(d); showTab('push'); toast('已载入草稿');
}

async function sendDraft(id) {
  if (!confirm('确认发送这条草稿？')) return;
  try { await api('send', {draftId:id, title:'', body:''}); toast('已发送'); await load(); }
  catch(e) { toast(e.message, 3000); }
}

async function deleteDraft(id) {
  if (!confirm('删除这条草稿？')) return;
  try { await api('delete_draft', {id}); toast('已删除'); await load(); }
  catch(e) { toast(e.message, 3000); }
}

function cloneNotice(id) {
  const n = (state.pushLogs || []).find(x => x.id === id) || (state.notices || []).find(x => x.id === id);
  if (!n) return;
  resetPushForm(); fillPushForm(n); showTab('push'); toast('已复制为草稿，可修改后发送');
}

async function deactivate(id) {
  if (!confirm('下线后客户端不再显示这条推送，确认？')) return;
  try { await api('deactivate_notice', {id}); toast('已下线'); await load(); }
  catch(e) { toast(e.message, 3000); }
}

$('loginBtn').onclick = async () => {
  token = $('tokenInput').value.trim();
  if (!token) return;
  localStorage.setItem('tg_admin_token', token);
  try { await load(); } catch(e) { showLogin(e.message); }
};
$('tokenInput').onkeydown = (e) => { if (e.key === 'Enter') $('loginBtn').click(); };
$('logoutBtn').onclick = () => { localStorage.removeItem('tg_admin_token'); token=''; state=null; showLogin(); };
$('refreshBtn').onclick = () => load();
$('saveDraftBtn').onclick = saveDraft;
$('sendBtn').onclick = sendNow;
$('resetPushBtn').onclick = resetPushForm;
for (const b of document.querySelectorAll('.tabs button')) b.onclick = () => showTab(b.dataset.tab);

(async function start() {
  if (!token) { showLogin(); return; }
  await load();
})();
</script>
</body>
</html>
