const $ = id => document.getElementById(id);
const question = 'Atlas 的回归报告保留多少天？';
let fixture;
let selected = 'A';
let busy = false;

async function call(path, key, method = 'GET', body) {
  const headers = key ? { 'X-User-Key': key } : {};
  if (body) headers['Content-Type'] = 'application/json';
  const response = await fetch(path, {
    method, headers, body: body && JSON.stringify(body), cache: 'no-store',
    signal: AbortSignal.timeout(100000)
  });
  if (!response.ok) throw new Error(`HTTP ${response.status}`);
  return response.status === 204 ? null : response.json();
}

function sourcePath(team) {
  return `/memories/${team.memoryId}/sources/${team.sourceSeq}?sessionId=${team.sessionId}`;
}

function render() {
  const team = fixture.teams[selected];
  for (const name of ['A', 'B']) {
    $('team-' + name.toLowerCase()).setAttribute('aria-pressed', String(name === selected));
  }
  $('team-title').textContent = selected + ' 团队';
  $('access').textContent = team.allowed ? '已授权' : '授权已撤销';
  $('answer').textContent = team.answer ?? '还没有提问';
  $('citations').textContent = team.citations ?? '';
  $('matches').textContent = team.matches ?? '还没有搜索';
  $('source-path').textContent = sourcePath(team);
  $('source-result').textContent = team.source ?? '还没有打开链接';
  $('grant').hidden = selected !== 'A';
  $('grant').textContent = team.allowed ? '撤销 A 的授权' : '恢复 A 的授权';
}

async function search(team) {
  const result = await call(`/memories/search?q=Atlas&sessionId=${team.sessionId}`, team.key);
  team.allowed = result.matches.some(item => item.id === team.memoryId);
  team.matches = result.matches.map(item => item.label + ' · ' + item.value).join('\n') || '无搜索结果';
}

async function readSource(team) {
  try {
    team.source = 'HTTP 200 · ' + (await call(sourcePath(team), team.key)).content;
  } catch (error) {
    if (error.message !== 'HTTP 404') throw error;
    team.source = 'HTTP 404 · 当前团队成员无法读取这条原文';
  }
}

async function run(label, action) {
  if (busy) return;
  busy = true;
  const buttons = document.querySelectorAll('#workspace button');
  buttons.forEach(button => button.disabled = true);
  $('status').textContent = label;
  try {
    await action(fixture.teams[selected]);
    $('status').textContent = '';
  } catch (error) {
    $('status').textContent = '操作失败 · ' + error.message;
  } finally {
    render();
    buttons.forEach(button => button.disabled = false);
    busy = false;
  }
}

async function ask(team) {
  const turn = await call(`/sessions/${team.sessionId}/chat`, team.key, 'POST', {
    id: crypto.randomUUID(), content: question, useMemory: true, independent: true
  });
  team.answer = turn.assistant.content;
  const sources = turn.recall?.sources ?? [];
  team.citations = sources.length
    ? sources.map(source => `[${source.number}] ${source.label} · ${source.value}`).join('\n')
    : '本次没有记忆引用';
}

try {
  const [model, demo] = await Promise.all([call('/model'), call('/team-test-local.json')]);
  if (model.provider !== 'deepseek') throw new Error('当前服务未使用 DeepSeek');
  fixture = demo;
  $('provider').textContent = '真实模型 · ' + model.model;
  for (const name of ['A', 'B']) {
    $('team-' + name.toLowerCase()).onclick = () => {
      selected = name;
      run('正在检查当前团队权限…', search);
    };
  }
  $('ask').onclick = () => run('正在向 DeepSeek 提问…', ask);
  $('search').onclick = () => run('正在搜索…', search);
  $('source').onclick = () => run('正在读取原文…', readSource);
  $('grant').onclick = () => run('正在更新 A 的授权…', async team => {
    const revoke = team.allowed;
    await call(team.grantPath, fixture.ownerKey, revoke ? 'DELETE' : 'PUT');
    team.allowed = !revoke;
    team.answer = null;
    team.citations = null;
    await search(team);
    await readSource(team);
  });
  $('workspace').hidden = false;
  await run('正在检查 A 团队权限…', search);
} catch (error) {
  $('status').textContent = '测试数据不可用 · ' + error.message + '。请从本机团队测试服务打开此页。';
}
