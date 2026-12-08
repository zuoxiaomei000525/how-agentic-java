/* 智能体工作台（Java 版）界面逻辑 */
'use strict';

const state = { tasks: [], current: null, detail: null, previewPort: 18781 };

const $ = (id) => document.getElementById(id);

function toast(text) {
  const el = $('toast');
  el.textContent = text;
  el.hidden = false;
  setTimeout(() => (el.hidden = true), 2600);
}

async function api(path, options = {}) {
  const resp = await fetch(path, {
    headers: { 'Content-Type': 'application/json', 'Origin': location.origin },
    ...options,
  });
  const text = await resp.text();
  let data = {};
  try { data = JSON.parse(text); } catch (e) { data = { raw: text }; }
  if (!resp.ok) {
    const msg = data.error || ('请求失败 HTTP ' + resp.status);
    throw new Error(msg);
  }
  return data;
}

function esc(value) {
  return String(value == null ? '' : value)
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

const KIND_LABEL = { general: '自定义任务', webpage: '示例：制作活动网页', code_repair: '示例：修复预约程序', settlement: '收入汇总' };

async function refresh() {
  const data = await api('/api/state');
  state.tasks = data.tasks;
  state.previewPort = data.preview_port;
  const dot = $('engine-dot');
  dot.className = 'dot ' + (data.runtime && data.runtime.available ? 'on' : 'off');
  $('engine-name').textContent = data.runtime && data.runtime.available
    ? (data.runtime.backend || '沙盒可用') : '环境未就绪';
  $('slots').textContent = '并发 ' + data.slots + ' · 运行 ' + data.active + ' · 查看 ' + data.inspections;
  const model = data.model;
  if (model) {
    $('model-button').querySelector('.dot').className = 'dot on';
    $('model-button').lastChild.textContent = ' 模型：' + (model.model || '-');
  } else {
    $('model-button').querySelector('.dot').className = 'dot';
    $('model-button').lastChild.textContent = ' 连接模型';
  }
  renderTaskList();
  if (state.current) { await loadTask(state.current); }
}

function renderTaskList() {
  const nav = $('tasks');
  $('task-count').textContent = String(state.tasks.length).padStart(2, '0');
  nav.innerHTML = '';
  for (const task of state.tasks) {
    const btn = document.createElement('button');
    btn.className = task.id === state.current ? 'active' : '';
    const statusText = STATUS_LABEL[task.status] || task.status;
    btn.innerHTML = esc(task.title) + '<small>' + esc(statusText) + '</small>';
    btn.onclick = () => openTask(task.id);
    nav.appendChild(btn);
  }
}

const STATUS_LABEL = {
  queued: '等待执行位置', running: '运行中', pausing: '正在暂停', paused: '已暂停',
  cancelling: '正在取消', cancelled: '已取消', failed: '失败', completed: '已完成',
  needs_review: '结果待核对',
};

const STATUS_COLOR = {
  running: '#286c54', completed: '#286c54', paused: '#c9a15a',
  failed: '#b0483c', needs_review: '#b0483c', queued: '#8a9a8f',
};

async function openTask(id) {
  state.current = id;
  $('welcome').hidden = true;
  $('workspace').hidden = false;
  $('page-location').textContent = '任务详情';
  await loadTask(id);
}

async function loadTask(id) {
  const detail = await api('/api/tasks/' + id);
  state.detail = detail;
  const task = detail.task;
  $('task-id').textContent = '任务 ' + task.id;
  $('task-title').textContent = task.title;
  $('task-stage').textContent = esc(task.stage || '');
  $('task-status').textContent = STATUS_LABEL[task.status] || task.status;
  $('task-status').style.color = STATUS_COLOR[task.status] || '#29463a';
  $('calls').textContent = task.calls || 0;
  $('tokens').textContent = task.tokens || 0;
  renderActions(task);
  renderEvents(detail.events);
  const files = (task.artifact && task.artifact.files) || [];
  if (files.some((f) => f.path === 'index.html')) {
    $('download').hidden = false;
    $('download').href = '/api/tasks/' + id + '/download';
    $('view-caption').textContent = files.length + ' 个交付文件';
  } else {
    $('download').hidden = false;
    $('download').href = '/api/tasks/' + id + '/download';
    $('view-caption').textContent = files.length + ' 个交付文件';
  }
  selectTab(currentTab());
}

function renderActions(task) {
  const box = $('task-actions');
  box.innerHTML = '';
  const add = (label, action, disabled) => {
    const btn = document.createElement('button');
    btn.textContent = label;
    btn.disabled = !!disabled;
    btn.onclick = async () => {
      try { await api('/api/tasks/' + task.id + '/' + action, { method: 'POST', body: '{}' }); toast('已执行：' + label); }
      catch (e) { toast('操作失败：' + e.message); }
    };
    box.appendChild(btn);
  };
  const s = task.status;
  if (s === 'queued' || s === 'running') add('暂停', 'pause');
  if (s === 'paused' || s === 'failed') add('继续任务', 'resume');
  if (!['completed', 'cancelled'].includes(s)) add('取消', 'cancel');
  if (s === 'needs_review') add('核对并继续', 'review');
  if (['completed', 'paused', 'failed', 'needs_review', 'cancelled'].includes(s)) {
    add('打开电脑', 'open_desktop');
  }
  if (detailHasDesktop()) add('关闭电脑', 'close_desktop');
}

function detailHasDesktop() {
  const d = state.detail;
  return d && d.desktop_expires != null;
}

function renderEvents(events) {
  const box = $('events');
  box.innerHTML = '';
  if (!events || !events.length) { box.textContent = '暂无执行记录'; return; }
  for (const ev of events) {
    const div = document.createElement('div');
    const at = new Date((ev.at || 0) * 1000).toLocaleTimeString();
    div.innerHTML = '<span class="ev-kind">' + esc(at) + ' · ' + esc(ev.kind) + '</span><br>' + esc(shortBody(ev.body));
    box.appendChild(div);
  }
}

function shortBody(body) {
  if (body == null) return '';
  if (typeof body === 'string') return body.length > 120 ? body.slice(0, 120) + '…' : body;
  try {
    const s = JSON.stringify(body);
    return s.length > 120 ? s.slice(0, 120) + '…' : s;
  } catch (e) { return String(body); }
}

function currentTab() {
  const sel = document.querySelector('.tabs button.selected');
  return sel ? sel.dataset.tab : 'preview';
}

function selectTab(tab) {
  document.querySelectorAll('.tabs button').forEach((b) =>
    b.classList.toggle('selected', b.dataset.tab === tab));
  const view = $('view');
  const task = state.detail.task;
  const files = (task.artifact && task.artifact.files) || [];
  if (tab === 'preview') {
    if (files.some((f) => f.path === 'index.html')) {
      view.innerHTML = '<iframe sandbox="allow-scripts allow-forms" src="http://127.0.0.1:' +
        state.previewPort + '/task/' + task.id + '/index.html"></iframe>';
      $('view-caption').textContent = '作品预览（iframe sandbox + CSP 隔离，禁止外连）';
    } else {
      view.innerHTML = '<pre>该任务未生成 index.html；请在「交付文件」中查看产物。</pre>';
      $('view-caption').textContent = '';
    }
  } else if (tab === 'desktop') {
    view.innerHTML = '<pre>加载沙盒终端日志…</pre>';
    api('/api/tasks/' + task.id + '/session').then((d) => {
      view.innerHTML = '<pre>' + esc(d.session || '（暂无活动记录）') + '</pre>';
    }).catch((e) => { view.innerHTML = '<pre>读取失败：' + esc(e.message) + '</pre>'; });
    $('view-caption').textContent = 'Agent 电脑（Java 模拟沙盒的活动日志；真实桌面见 Python 版 Docker 沙盒）';
  } else if (tab === 'files') {
    view.innerHTML = '<table><tr><th>文件</th><th>大小</th><th>摘要</th></tr>' + files.map((f) =>
      '<tr><td><a href="#" data-path="' + esc(f.path) + '">' + esc(f.path) + '</a></td><td>' +
      (f.size || 0) + ' B</td><td>' + esc(String(f.sha256 || '').slice(0, 12)) + '…</td></tr>'
    ).join('') + '</table>';
    view.querySelectorAll('a[data-path]').forEach((a) => {
      a.onclick = async (e) => {
        e.preventDefault();
        try {
          const d = await api('/api/tasks/' + task.id + '/file?path=' + encodeURIComponent(a.dataset.path));
          const modal = document.createElement('dialog');
          modal.innerHTML = '<div class="dialog-top"><b>' + esc(a.dataset.path) + '</b><button data-close>×</button></div>' +
            '<pre style="max-height:70vh;overflow:auto">' + esc(d.content) + '</pre>';
          modal.open = true;
          modal.querySelector('[data-close]').onclick = () => modal.close();
          document.body.appendChild(modal);
        } catch (err) { toast('读取失败：' + err.message); }
      };
    });
    $('view-caption').textContent = '仅展示 output/ 内的交付文件；下载包同此清单';
  } else if (tab === 'brief') {
    view.innerHTML = '<pre>' + esc(task.prompt || '') + '</pre><p>材料清单：' +
      (task.attachments && task.attachments.length ? esc(task.attachments.map((a) => a.name).join('、')) : '无') + '</p>';
    $('view-caption').textContent = '任务要求与上传材料';
  } else if (tab === 'timeline') {
    const t = state.detail.timeline || {};
    const phases = t.seconds_by_phase || {};
    view.innerHTML = '<table><tr><th>阶段</th><th>秒数</th></tr>' +
      Object.entries(phases).map(([k, v]) => '<tr><td>' + esc(k) + '</td><td>' + v + '</td></tr>').join('') +
      '</table><p>未知区间数：' + (t.incomplete_intervals || 0) + '（中断导致无法确定结束时间的区间）</p>' +
      '<p>资源限制（模拟沙盒配置上限）：CPU 1 · 内存 1536 MB · PID 512 · 网络 none</p>';
    $('view-caption').textContent = '分阶段耗时分布（Python 版逐段对应 queue/environment/model/tool/delivery/archive/release）';
  }
}

document.querySelectorAll('.tabs button').forEach((b) => b.onclick = () => selectTab(b.dataset.tab));

$('new-task').onclick = () => { $('task-dialog').showModal(); };
$('start-example').onclick = () => {
  $('task-dialog').showModal();
  const form = $('task-form');
  form.elements.kind.value = 'webpage';
  form.elements.title.value = '周末放映室活动网页';
  form.elements.prompt.value = '为周末放映室制作一个中文活动网页，交付 output/index.html。' +
    '第一步先写出可以打开的首页草稿，包含活动标题和三场放映的卡片；' +
    '随后补充本地报名表单，检查必填项和所选场次，提交后显示确认信息。' +
    '不使用外部资源，报名不发送到远端。检查页面后交付使用说明。';
};

$('model-button').onclick = () => $('model-dialog').showModal();

$('model-form').onsubmit = async (e) => {
  e.preventDefault();
  const f = e.target;
  const err = f.querySelector('.form-error');
  try {
    await api('/api/model', { method: 'POST', body: JSON.stringify({
      base: f.elements.base.value, model: f.elements.model.value, key: f.elements.key.value }) });
    f.reset();
    $('model-dialog').close();
    toast('模型已连接；提交任务后才开始调用');
    await refresh();
  } catch (ex) { err.textContent = ex.message; }
};

const pendingMaterials = [];
$('material-input').onchange = (e) => {
  pendingMaterials.length = 0;
  const list = $('material-list');
  list.innerHTML = '';
  for (const file of e.target.files) {
    if (file.size > 2 * 1024 * 1024) { toast('单份材料不能超过 2 MB：' + file.name); continue; }
    const reader = new FileReader();
    reader.onload = () => {
      // 分块转换避免大文件展开超栈（单份上限 2 MB）。
      const bytes = new Uint8Array(reader.result);
      let binary = '';
      const chunkSize = 8192;
      for (let i = 0; i < bytes.length; i += chunkSize) {
        binary += String.fromCharCode.apply(null, bytes.subarray(i, i + chunkSize));
      }
      pendingMaterials.push({ name: file.name, data: btoa(binary) });
      const div = document.createElement('div');
      div.textContent = '＋ ' + file.name + '（' + file.size + ' B）';
      list.appendChild(div);
    };
    reader.readAsArrayBuffer(file);
  }
};

$('task-form').onsubmit = async (e) => {
  e.preventDefault();
  const f = e.target;
  const err = f.querySelector('.form-error');
  const body = {
    title: f.elements.title.value.trim(),
    prompt: f.elements.prompt.value.trim(),
    kind: f.elements.kind.value,
    attachments: pendingMaterials,
    request_key: 'wb-' + Date.now().toString(36),
  };
  try {
    const task = await api('/api/tasks', { method: 'POST', body: JSON.stringify(body) });
    f.reset();
    pendingMaterials.length = 0;
    $('material-list').innerHTML = '';
    $('task-dialog').close();
    toast('任务已提交，等待执行位置');
    await refresh();
    openTask(task.id);
  } catch (ex) { err.textContent = ex.message; }
};

document.querySelectorAll('dialog [data-close]').forEach((b) =>
  b.onclick = () => b.closest('dialog').close());

refresh();
setInterval(refresh, 2500);
