const $ = selector => document.querySelector(selector);
const historyPanel = $('#history');
const input = $('#text');
const useMemory = $('#use-memory');
const independentChat = $('#independent-chat');
const editor = $('#editor');
const deleteDialog = $('#delete-dialog');
const memoryDialog = $('#memory-dialog');
const drafts = new Map();
let sessions = [];
let current;
let messages = [];
let selection = 0;
let editingId;
let notification;
let modelNote;
let memoryView = 0;
let memoryPoll;
let memorySection = 'facts';

function element(tag, className, text) {
  const node = document.createElement(tag);
  node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function icon(name) {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  const use = document.createElementNS(ns, 'use');
  use.setAttribute('href', '#' + name);
  svg.setAttribute('aria-hidden', 'true');
  svg.append(use);
  return svg;
}

function notify(text) {
  clearTimeout(notification);
  const notice = $('#notice');
  (document.querySelector('dialog[open]') || document.body).append(notice);
  notice.textContent = text;
  notice.hidden = false;
  notification = setTimeout(() => notice.hidden = true, 3400);
}

async function request(path, method = 'GET', data, onDelta) {
  let response;
  const status = $('#status');
  try {
    const url = path === '/model' || path === '/memories' || path.startsWith('/memories/')
      ? path : '/sessions' + path;
    response = await fetch(url, {
      method,
      headers: data && { 'Content-Type': 'application/json' },
      body: data && JSON.stringify(data),
      signal: AbortSignal.timeout(onDelta ? 125000 : 12000)
    });
  } catch {
    status.classList.remove('connected');
    status.textContent = '未连接';
    throw new Error('连接失败，请检查本地服务后重试');
  }
  const connected = response.status < 500 || response.status === 502;
  status.classList.toggle('connected', connected);
  status.textContent = connected ? '已连接' : '异常';
  if (response.status === 204) return;
  if (onDelta && response.ok) return readChatStream(response, onDelta);
  const payload = await response.json();
  if (!response.ok) throw new Error(payload.message || '操作失败，请重试');
  return payload;
}

async function readChatStream(response, onDelta) {
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
  let pending = '';
  try {
    while (true) {
      const { done, value } = await reader.read().catch(() => {
        throw new Error('回复连接中断，请重试');
      });
      if (done) throw new Error('回复连接中断，请重试');
      const lines = (pending + value).split('\n');
      pending = lines.pop();
      for (const line of lines) {
        if (!line) continue;
        const event = JSON.parse(line);
        if (event.type === 'delta') onDelta(event.text);
        if (event.type === 'done') return event.turn;
        if (event.type === 'error') throw new Error(event.message);
      }
    }
  } finally {
    await reader.cancel().catch(() => {});
    reader.releaseLock();
  }
}

function day(timestamp) {
  const date = new Date(timestamp);
  if (date.toDateString() === new Date().toDateString()) return '今天';
  return date.toLocaleDateString('zh-CN');
}

function time(timestamp) {
  return new Date(timestamp).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
}

function renderList() {
  const nav = $('#sessions');
  nav.replaceChildren();
  const query = $('#filter').value.trim().toLowerCase();
  const visible = sessions.filter(item => item.title.toLowerCase().includes(query));
  $('#total').textContent = visible.length;
  for (const item of visible) {
    const button = element('button', 'session');
    if (item.id === current?.id) button.setAttribute('aria-current', 'page');
    const date = day(item.updatedAt);
    button.append(icon('chat'), element('b', '', item.title),
      element('time', '', date === '今天' ? time(item.updatedAt) : date),
      element('small', '', item.lastMessage || '暂无消息'));
    button.onclick = () => openSession(item);
    nav.append(button);
  }
  if (!visible.length) nav.append(element('p', '', query ? '没有找到匹配的会话' : '还没有会话'));
}

function emptyState(title, description, showButton = false) {
  $('#empty').hidden = !title;
  $('#empty h2').textContent = title;
  $('#empty p').textContent = description;
  $('#empty .create').hidden = !showButton;
}

function renderHistory() {
  const container = $('#messages');
  container.replaceChildren();
  let previousDay;
  for (const item of messages) {
    const date = day(item.createdAt);
    if (previousDay !== date) {
      container.append(element('div', 'day', date));
      previousDay = date;
    }
    const fromUser = item.role === 'user';
    const article = element('article', 'message ' + item.role);
    const avatar = element('div', 'avatar');
    avatar.append(icon(fromUser ? 'user' : 'bot'));
    const body = element('div', 'message-body');
    const byline = element('div', 'byline', fromUser ? '我' : '小智');
    byline.append(element('time', '', time(item.createdAt)));
    body.append(byline, element('p', 'bubble', item.content));
    if (item.recall) body.append(renderRecall(item.recall));
    article.append(avatar, body);
    container.append(article);
  }
  emptyState(messages.length ? '' : '开始一段对话', '在下方输入问题，和小智聊聊。');
  $('#count').textContent = current.messageCount + ' 条消息';
}

function renderRecall(recall) {
  const info = element('section', 'recall-info');
  const label = {
    off: '记忆已关闭',
    empty: '暂无可召回的记忆',
    context: '使用了长期记忆',
    keyword: '关键词检索',
    hybrid: '关键词 + 向量检索'
  };
  info.append(element('p', 'recall-mode', label[recall.mode]));
  for (const source of recall.sources) {
    const detail = element('details', 'recall-source');
    detail.append(element('summary', '', '来源 [' + source.number + '] · ' + source.sessionTitle),
      element('p', 'memory-meta', source.label + ' · ' + source.value),
      element('blockquote', '', source.content));
    info.append(detail);
  }
  return info;
}

function pageMessages(page) {
  return page.messages.map(message => ({ ...message, recall: page.recallByMessage?.[message.seq] }));
}

function updateComposer() {
  const draft = drafts.get(current.id);
  const ai = draft.role === 'chat';
  const pending = ai && draft.sending;
  input.disabled = draft.sending;
  $('#delete-session').disabled = draft.sending;
  const displayed = pending ? '' : draft.text;
  if (input.value !== displayed) input.value = displayed;
  input.maxLength = ai ? 5000 : 10000;
  $('#send').disabled = draft.sending || !draft.text.trim();
  const placeholders = { chat: '给小智发消息…', user: '手动输入我的提问…', assistant: '手动输入小智的回复…' };
  input.placeholder = placeholders[draft.role];
  $('.note').textContent = ai ? modelNote : '手动录入 · 只保存这条消息';
  $('#recall-options').hidden = !ai;
  useMemory.checked = draft.useMemory ?? true;
  independentChat.checked = draft.independent ?? false;
  useMemory.disabled = independentChat.disabled = draft.sending;
  $('#pending').hidden = !pending;
  $('#pending .user .bubble').textContent = pending ? draft.text : '';
  renderPendingReply(pending ? draft.reply : '');
  $('#empty').hidden = pending || messages.length > 0;
  for (const button of $('#roles').children) {
    button.setAttribute('aria-pressed', String(button.dataset.role === draft.role));
    button.disabled = draft.sending;
  }
}

function renderPendingReply(reply) {
  const message = $('#pending .assistant');
  message.hidden = !reply;
  message.querySelector('.bubble').textContent = reply;
  $('#pending > p').hidden = Boolean(reply);
}

async function openSession(session) {
  const version = ++selection;
  current = session;
  document.body.classList.remove('expanded');
  $('#heading').textContent = session?.title ?? '会话记录';
  $('#rename').hidden = $('#details').hidden = $('#delete-session').hidden = !session;
  $('#delete-session').disabled = Boolean(drafts.get(session?.id)?.sending);
  $('#count').textContent = '';
  $('#earlier').hidden = $('.bottom').hidden = true;
  $('#pending').hidden = true;
  $('#messages').replaceChildren();
  emptyState('', '');
  renderList();
  if (!session) {
    messages = [];
    sessionStorage.removeItem('selected');
    emptyState('开始第一段会话', '创建会话后，可以在这里记录和查看消息。', true);
    return;
  }
  sessionStorage.setItem('selected', session.id);

  try {
    const page = await request('/' + session.id + '/messages');
    if (version !== selection) return;
    messages = pageMessages(page);
    $('#earlier').hidden = !page.hasMore;
    $('#earlier').disabled = false;
    $('.bottom').hidden = false;
    if (!drafts.has(session.id)) drafts.set(session.id, { role: 'chat', text: '' });
    renderHistory();
    updateComposer();
    historyPanel.scrollTop = historyPanel.scrollHeight;
  } catch (error) {
    if (version === selection) emptyState('读取失败', error.message + '，请重新选择会话。');
  }
}

$('#earlier').onclick = async () => {
  const version = selection;
  $('#earlier').disabled = true;
  try {
    const page = await request('/' + current.id + '/messages?before=' + messages[0].seq);
    if (version !== selection) return;
    const height = historyPanel.scrollHeight;
    messages.unshift(...pageMessages(page));
    $('#earlier').hidden = !page.hasMore;
    renderHistory();
    historyPanel.scrollTop += historyPanel.scrollHeight - height;
  } catch (error) {
    notify(error.message);
  } finally {
    if (version === selection) $('#earlier').disabled = false;
  }
};

function editTitle(session) {
  editingId = session?.id;
  $('#editor-title').textContent = session ? '重命名会话' : '新建会话';
  $('#confirm').textContent = session ? '保存' : '创建';
  $('#name').value = session?.title || '';
  $('#name').setCustomValidity('');
  editor.showModal();
  $('#name').select();
}

$('#name').oninput = () => $('#name').setCustomValidity('');
$('#title-form').onsubmit = async event => {
  event.preventDefault();
  const title = $('#name').value.trim();
  if (!title) {
    $('#name').setCustomValidity('请输入会话名称');
    $('#name').reportValidity();
    return;
  }
  $('#confirm').disabled = true;
  try {
    $('#filter').value = '';
    if (editingId) {
      await request('/' + editingId, 'PATCH', { title });
      current.title = title;
      $('#heading').textContent = title;
      renderList();
    } else {
      const session = await request('', 'POST', { title });
      sessions.unshift(session);
      await openSession(session);
      $('#sessions').scrollTop = 0;
    }
    editor.close();
    input.focus();
  } catch (error) {
    notify(error.message);
  } finally {
    $('#confirm').disabled = false;
  }
};

input.oninput = () => {
  const draft = drafts.get(current.id);
  draft.text = input.value;
  draft.id = null;
  updateComposer();
};
input.onkeydown = event => {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault();
    $('#composer').requestSubmit();
  }
};
for (const [control, key] of [[useMemory, 'useMemory'], [independentChat, 'independent']]) {
  control.onchange = () => {
    const draft = drafts.get(current.id);
    draft[key] = control.checked;
    draft.id = null;
  };
}
for (const button of $('#roles').children) {
  button.onclick = () => {
    const draft = drafts.get(current.id);
    if (draft.role !== button.dataset.role) draft.id = null;
    draft.role = button.dataset.role;
    updateComposer();
    input.focus();
  };
}

$('#composer').onsubmit = async event => {
  event.preventDefault();
  const session = current;
  const draft = drafts.get(session.id);
  if (!draft.text.trim() || draft.sending) return;
  if (draft.text.length > input.maxLength) {
    notify('这条消息最多支持 ' + input.maxLength + ' 个字符');
    return;
  }
  draft.sending = true;
  draft.reply = '';
  updateComposer();
  historyPanel.scrollTop = historyPanel.scrollHeight;
  try {
    // 网络超时后保留原编号，重试同一条消息不会重复入库。
    draft.id ??= crypto.randomUUID();
    const payload = { id: draft.id, content: draft.text };
    let additions;
    if (draft.role === 'chat') {
      payload.useMemory = useMemory.checked;
      payload.independent = independentChat.checked;
      const turn = await request('/' + session.id + '/chat/stream', 'POST', payload, delta => {
        draft.reply += delta;
        if (session === current && !$('#pending').hidden) {
          const nearBottom = historyPanel.scrollHeight - historyPanel.scrollTop - historyPanel.clientHeight < 60;
          renderPendingReply(draft.reply);
          if (nearBottom) historyPanel.scrollTop = historyPanel.scrollHeight;
        }
      });
      additions = [turn.user, { ...turn.assistant, recall: turn.recall }];
    } else {
      payload.role = draft.role;
      additions = [await request('/' + session.id + '/messages', 'POST', payload)];
    }
    draft.text = '';
    draft.id = null;
    for (const message of additions) {
      if (session === current && messages.some(item => item.id === message.id)) continue;
      if (session === current) messages.push(message);
      session.messageCount += 1;
    }
    const last = additions.at(-1);
    session.lastMessage = last.content;
    session.updatedAt = last.createdAt;
    sessions = [session, ...sessions.filter(item => item !== session)];
    renderList();
    $('#sessions').scrollTop = 0;
    if (session === current) {
      renderHistory();
      historyPanel.scrollTop = historyPanel.scrollHeight;
    }
  } catch (error) {
    notify(error.message);
  } finally {
    draft.sending = false;
    draft.reply = '';
    if (session === current) {
      updateComposer();
      input.focus();
    }
  }
};

$('#details').onclick = () => {
  const list = $('#metadata');
  list.replaceChildren();
  const details = {
    '会话名称': current.title,
    '会话 ID': current.id,
    '创建时间': new Date(current.createdAt).toLocaleString('zh-CN'),
    '消息数量': current.messageCount,
    '存储位置': $('#storage').textContent
  };
  for (const [name, value] of Object.entries(details)) {
    const entry = element('dd', '', value);
    if (name === '会话 ID') {
      const copy = element('button', 'icon');
      copy.setAttribute('aria-label', '复制会话 ID');
      copy.append(icon('copy'));
      copy.onclick = async () => {
        try {
          await navigator.clipboard.writeText(value);
          copy.replaceChildren(icon('check'));
        } catch {
          notify('请选中会话 ID 手动复制');
        }
      };
      entry.append(copy);
    }
    list.append(element('dt', '', name), entry);
  }
  $('#info-dialog').showModal();
};

$('#delete-session').onclick = () => {
  $('#delete-description').textContent = '将永久删除「' + current.title + '」及其所有消息。';
  deleteDialog.showModal();
};

deleteDialog.oncancel = event => {
  if ($('#confirm-delete').disabled) event.preventDefault();
};

$('#delete-form').onsubmit = async event => {
  event.preventDefault();
  const session = current;
  const confirm = $('#confirm-delete');
  const cancel = deleteDialog.querySelector('.cancel');
  confirm.disabled = cancel.disabled = true;
  try {
    await request('/' + session.id, 'DELETE');
    drafts.delete(session.id);
    sessions = sessions.filter(item => item.id !== session.id);
    deleteDialog.close();
    await openSession(sessions[0] ?? null);
    notify('会话已删除');
  } catch (error) {
    notify(error.message);
  } finally {
    confirm.disabled = cancel.disabled = false;
  }
};

function memoryStatus(memory) {
  return '第 ' + memory.version + ' 版 · ' + (memory.active ? '生效中' : '历史版本');
}

async function openMemory(id) {
  clearInterval(memoryPoll);
  const view = ++memoryView;
  $('#memory-back').hidden = false;
  $('#memory-sections').hidden = true;
  $('#memory-content').replaceChildren();
  $('#memory-status').textContent = '正在读取来源…';
  try {
    const versions = await request('/memories/' + id);
    if (!memoryDialog.open || view !== memoryView) return;
    $('#memory-status').textContent = '';
    $('#memory-title').textContent = versions[0].memory.label;
    for (const { memory, sources } of versions) {
      const section = element('section', 'memory-version');
      section.append(element('h3', '', memory.value), element('p', 'memory-meta', memoryStatus(memory)));
      for (const source of sources) {
        section.append(element('p', 'memory-meta', source.sessionTitle),
          element('blockquote', '', source.content));
      }
      $('#memory-content').append(section);
    }
  } catch (error) {
    if (memoryDialog.open && view === memoryView) $('#memory-status').textContent = error.message;
  }
}

function memoryButton(memory, status = memoryStatus(memory)) {
  const button = element('button', 'memory-row');
  button.append(element('strong', '', memory.label), element('span', 'memory-meta', status),
    element('span', '', memory.value));
  button.onclick = () => openMemory(memory.id);
  return button;
}

function showMemoryList() {
  clearInterval(memoryPoll);
  const view = ++memoryView;
  const status = $('#memory-status');
  const content = $('#memory-content');
  $('#memory-title').textContent = '记忆';
  $('#memory-back').hidden = true;
  $('#memory-sections').hidden = false;
  for (const button of $('#memory-sections').children) {
    button.setAttribute('aria-pressed', String(button.dataset.memorySection === memorySection));
  }
  content.replaceChildren();
  status.textContent = '正在读取记忆…';
  let shown;
  let loading = false;
  async function refresh() {
    if (loading || !memoryDialog.open || view !== memoryView) return;
    loading = true;
    try {
      const section = memorySection;
      const response = await request(section === 'facts' ? '/memories' : '/memories/context');
      if (!memoryDialog.open || view !== memoryView) return;
      const entries = section === 'facts' ? response : response[section];
      const empty = {
        facts: '还没有记忆。后台提取完成后会显示在这里。',
        projects: '还没有项目摘要。包含明确项目名的有效事实会整理到这里。',
        preferences: '还没有长期偏好。同一偏好在至少两个会话得到确认后会显示在这里。'
      };
      status.textContent = entries.length ? '' : empty[section];
      const snapshot = JSON.stringify(entries);
      if (snapshot === shown) return;
      shown = snapshot;
      if (section === 'projects') {
        content.replaceChildren(...entries.map(project => {
          const group = element('section', 'memory-project');
          group.append(element('h3', '', project.name), ...project.facts.map(memory => memoryButton(memory)));
          return group;
        }));
      } else if (section === 'preferences') {
        content.replaceChildren(...entries.map(({ memory, sourceSessions }) =>
          memoryButton(memory, memoryStatus(memory) + ' · ' + sourceSessions + ' 个会话确认')));
      } else {
        content.replaceChildren(...entries.map(memory => memoryButton(memory)));
      }
    } catch (error) {
      if (memoryDialog.open && view === memoryView) status.textContent = error.message;
    } finally {
      loading = false;
    }
  }
  refresh();
  memoryPoll = setInterval(refresh, 3000);
}

$('#show-memories').onclick = () => {
  memoryDialog.showModal();
  showMemoryList();
};
for (const button of $('#memory-sections').children) {
  button.onclick = () => {
    memorySection = button.dataset.memorySection;
    showMemoryList();
  };
}
$('#memory-back').onclick = showMemoryList;
memoryDialog.onclose = () => {
  ++memoryView;
  clearInterval(memoryPoll);
};

for (const button of document.querySelectorAll('.create')) button.onclick = () => editTitle();
for (const button of document.querySelectorAll('.cancel')) button.onclick = () => button.closest('dialog').close();
$('#rename').onclick = () => editTitle(current);
$('#filter').oninput = renderList;
$('.collapse').onclick = () => {
  document.body.classList.remove('expanded');
  if (matchMedia('(min-width: 801px)').matches) document.body.classList.add('collapsed');
};
$('.expand').onclick = () => {
  document.body.classList.remove('collapsed');
  if (matchMedia('(max-width: 800px)').matches) document.body.classList.add('expanded');
};
$('#shade').onclick = () => document.body.classList.remove('expanded');
document.addEventListener('keydown', event => {
  if (event.key === 'Escape') document.body.classList.remove('expanded');
});

function drawWaves() {
  const canvas = $('#waves');
  canvas.width = 600;
  canvas.height = 370;
  const ctx = canvas.getContext('2d');
  for (let i = 0; i < 39; i++) {
    ctx.beginPath();
    ctx.moveTo(-10, 96 + i * 5.8);
    ctx.bezierCurveTo(185, -30 + i * 9, 325, 405 - i * 3, 615, 90 + i * 5.3);
    ctx.strokeStyle = 'rgba(96, 225, 190, ' + (0.34 - i * .007) + ')';
    ctx.lineWidth = 1.3;
    ctx.stroke();
  }
}

drawWaves();
try {
  const [sessionList, config] = await Promise.all([request(''), request('/model')]);
  sessions = sessionList;
  $('#storage').textContent = config.database === 'MySQL' ? 'MySQL · agent_memory' : 'SQLite · agent-memory.db';
  modelNote = config.provider === 'deepseek'
    ? config.model + ' · DeepSeek 使用当前问题、会话上下文和启用后召回的事实'
    : 'Ollama · ' + config.model + ' · 仅使用当前会话的近期消息';
  renderList();
  if (sessions.length) {
    const last = sessionStorage.getItem('selected');
    await openSession(sessions.find(item => item.id === last) || sessions[0]);
  } else {
    await openSession(null);
  }
} catch (error) {
  emptyState('读不到会话列表', error.message + '，请刷新页面。');
}
