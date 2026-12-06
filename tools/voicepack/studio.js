'use strict';

const $ = id => document.getElementById(id);
const token = document.querySelector('meta[name="studio-token"]').content;
const active = new Set(['starting', 'generating', 'packaging', 'stopping']);
const stages = {
  starting: '正在准备', generating: '正在生成', packaging: '正在整理', stopping: '正在保存进度',
  trial_ready: '试听已就绪', completed: '语音包已完成', cancelled: '已暂停',
  interrupted: '等待继续', failed: '制作中断'
};
let state = {}, view = 'create', projects = [], connected = false, pending = false;
let reference = '', file = null, objectUrl = '', clipEnd = null, uploadController = null, uploading = false;
let autoName = '', sampleKey = '', lastProjectsKey = '', firstLoad = true, pollPromise, libraryVersion = 0;

function notice(id, text = '') {
  const node = $(id);
  if (node.textContent !== text) node.textContent = text;
  node.hidden = !text;
}
function pauseAudio(except) {
  document.querySelectorAll('audio').forEach(audio => { if (audio !== except) audio.pause(); });
}
document.addEventListener('play', event => {
  if (event.target.tagName === 'AUDIO') pauseAudio(event.target);
}, true);
function navigate(next) {
  pauseAudio();
  view = next;
  for (const button of document.querySelectorAll('nav button')) {
    const selected = button.dataset.view === next;
    $('view-' + button.dataset.view).hidden = !selected;
    if (selected) button.setAttribute('aria-current', 'page');
    else button.removeAttribute('aria-current');
  }
  window.scrollTo(0, 0);
  if (next === 'library') loadProjects();
  if (next === 'packages') loadPackages();
}
document.querySelectorAll('[data-view]').forEach(button => {
  button.onclick = () => { notice('error'); navigate(button.dataset.view); };
});
function controls() {
  const busy = active.has(state.status);
  const ready = connected && state.engineReady && state.ffmpegReady;
  document.querySelector('[data-view=task]').disabled = !state.projectId;
  $('form-fields').disabled = pending;
  $('create').disabled = !ready || !reference || !$('name').value.trim() || uploading || busy || pending;
  $('create').textContent = busy ? '当前项目制作中' : '生成样音';
  $('resume').disabled = $('build').disabled = !ready || pending || busy;
  $('cancel').disabled = !connected || pending;
  $('clip-use').disabled = !file || !connected || uploading || pending;
  for (const button of $('project-list').querySelectorAll('button')) {
    button.disabled = !connected || pending || (button.dataset.edit === 'true' && busy && button.dataset.id === state.projectId);
  }
}
function languageHint() {
  const chinese = $('locale').value === 'zh-CN';
  $('language-hint').textContent = chinese
    ? '中文可组合 0–9999 和一位小数。额外录制完整整数可以减少数字拼接，制作时间也会增加。'
    : '此语言包含 0–' + ($('extended').checked ? '999' : '299') + ' 的整数与 0–99.9 的一位小数。超出范围时手机会使用系统声音。';
}
$('name').oninput = controls;
$('locale').onchange = $('extended').onchange = languageHint;
languageHint();

function clipRange() {
  const start = $('clip-start').valueAsNumber, length = $('clip-length').valueAsNumber;
  if (!Number.isFinite(start) || !Number.isFinite(length) || start < 0 || length < 1 || length > 30) {
    throw Error('请填写起点，并选取 1–30 秒的录音。');
  }
  if (Number.isFinite($('reference-player').duration) && start + length > $('reference-player').duration + .02) {
    throw Error('所选片段超出了录音结尾，请调整起点或时长。');
  }
  return {start, length};
}
function invalidateReference() {
  if (uploadController) uploadController.abort();
  uploadController = null;
  reference = '';
  uploading = false;
  clipEnd = null;
  controls();
}
async function upload(range = null) {
  if (!file) return;
  invalidateReference();
  const controller = new AbortController();
  uploadController = controller;
  uploading = true;
  notice('error');
  $('reference-state').textContent = '正在检查录音…';
  controls();
  const headers = {'X-Tafeng-Token': token, 'X-Filename': encodeURIComponent(file.name)};
  if (range) {
    headers['X-Clip-Start'] = range.start;
    headers['X-Clip-Length'] = range.length;
  }
  try {
    const response = await fetch('/api/reference', {method:'POST', headers, body:file, signal:controller.signal});
    const result = await response.json();
    if (controller !== uploadController) return;
    if (!response.ok) throw Error(result.error || '无法导入录音。');
    reference = result.reference;
    $('reference-state').textContent = range
      ? '已选用 ' + range.start + '–' + Number((range.start + result.seconds).toFixed(2)) + ' 秒，共 ' + result.seconds.toFixed(1) + ' 秒。'
      : '已选用 ' + result.seconds.toFixed(1) + ' 秒录音。';
    if (range) $('clip-settings').open = false;
  } catch (err) {
    if (controller !== uploadController || err.name === 'AbortError') return;
    notice('error', err.message);
    $('reference-state').textContent = '请重新选择录音，或调整后使用所选片段。';
  } finally {
    if (controller === uploadController) { uploading = false; controls(); }
  }
}
function chooseFile(chosen) {
  if (!chosen) return;
  invalidateReference();
  notice('error');
  const player = $('reference-player');
  player.pause();
  player.onloadedmetadata = player.onerror = null;
  player.removeAttribute('src');
  if (objectUrl) URL.revokeObjectURL(objectUrl);
  objectUrl = '';
  file = null;
  player.hidden = $('clip-settings').hidden = true;
  $('clip-settings').open = false;
  $('file-title').textContent = '选择或拖入录音';
  $('file-info').textContent = 'WAV、MP3、M4A、FLAC、OGG · 最大 20 MB';
  $('reference-state').textContent = '选择没有配乐的单人录音，保留完整的一句话。';
  if (!/\.(wav|mp3|m4a|flac|ogg)$/i.test(chosen.name) || !chosen.size || chosen.size > 20 * 1024 * 1024) {
    notice('error', '请选择 20 MB 以内的 WAV、MP3、M4A、FLAC 或 OGG 文件。');
    controls();
    return;
  }
  file = chosen;
  if (!$('name').value.trim() || $('name').value === autoName) {
    autoName = chosen.name.replace(/\.[^.]+$/, '').slice(0, 40);
    $('name').value = autoName;
  }
  $('file-title').textContent = chosen.name;
  $('file-info').textContent = '点击或拖入以更换录音';
  $('clip-start').value = 0;
  $('clip-length').value = 10;
  $('clip-settings').hidden = false;
  $('reference-state').textContent = '正在读取录音时长…';
  objectUrl = URL.createObjectURL(chosen);
  player.onloadedmetadata = () => {
    if (chosen !== file) return;
    player.hidden = false;
    if (Number.isFinite(player.duration)) {
      $('clip-length').value = Math.max(1, Math.min(10, Math.floor(player.duration * 10) / 10));
      if (player.duration > 30) {
        $('clip-settings').open = true;
        $('reference-state').textContent = '录音共 ' + player.duration.toFixed(1) + ' 秒。请选择一段完整的人声后点击「使用这个片段」。';
        return;
      }
    }
    upload();
  };
  player.onerror = () => {
    if (file !== chosen) return;
    player.hidden = true;
    $('clip-listen').disabled = true;
    upload();
  };
  $('clip-listen').disabled = false;
  player.src = objectUrl;
  player.load();
  controls();
}
$('reference').onchange = event => {
  const selected = event.target.files[0];
  event.target.value = '';
  chooseFile(selected);
};
const zone = $('drop-zone');
zone.ondragover = event => { event.preventDefault(); zone.classList.add('drag'); };
zone.ondragleave = () => zone.classList.remove('drag');
zone.ondrop = event => {
  event.preventDefault();
  zone.classList.remove('drag');
  if (!pending) chooseFile(event.dataTransfer.files[0]);
};
for (const id of ['clip-start','clip-length']) $(id).oninput = () => {
  invalidateReference();
  $('reference-state').textContent = '片段已调整，点击「使用这个片段」确认。';
};
$('clip-listen').onclick = async () => {
  try {
    const {start, length} = clipRange();
    $('reference-player').currentTime = start;
    clipEnd = start + length;
    await $('reference-player').play();
  } catch (err) { notice('error', err.message); }
};
$('reference-player').ontimeupdate = () => {
  if (clipEnd !== null && $('reference-player').currentTime >= clipEnd) {
    $('reference-player').pause();
    clipEnd = null;
  }
};
$('clip-use').onclick = () => {
  try {
    const range = clipRange();
    $('reference-player').pause();
    upload(range);
  } catch (err) { notice('error', err.message); }
};
async function action(path, data = {}) {
  if (pending) return;
  pending = true;
  controls();
  pauseAudio();
  notice('error');
  try {
    const response = await fetch('/api/' + path, {method:'POST', headers:{
      'Content-Type':'application/json', 'X-Tafeng-Token':token
    }, body:JSON.stringify(data)});
    const result = await response.json();
    if (!response.ok) throw Error(result.error || '操作未完成，请重试。');
    // An older state request may still be finishing as the action returns.
    if (pollPromise) await pollPromise;
    await poll();
    navigate('task');
  } catch (err) { notice('error', err.message); }
  finally { pending = false; controls(); }
}
$('setup').onsubmit = event => {
  event.preventDefault();
  if ($('create').disabled) return;
  action('create', {reference, name:$('name').value.trim(), locale:$('locale').value,
    pace:$('pace').value,
    referenceLanguage:$('ref-language').value, referenceSource:$('ref-source').value.trim(), extended:$('extended').checked});
};
for (const id of ['cancel','resume','build']) $(id).onclick = () => action(id, {projectId:state.projectId});
$('redo-pace').onclick = () => action('pace',{projectId:state.projectId,pace:$('trial-pace').value});

const audition = $('audition');
function refreshAuditionButton() {
  const row = $('trial').querySelector('.sample[aria-current]');
  if (!row) return;
  const button = row.querySelector('button');
  const verb = audition.paused ? '播放' : '暂停';
  button.textContent = verb;
  button.setAttribute('aria-label', verb + ' ' + row.querySelector('p').textContent);
}
for (const event of ['play', 'pause', 'ended']) audition.addEventListener(event, refreshAuditionButton);
async function listen(url, caption, row = null) {
  const audio = $('audition');
  const src = new URL(url, location.origin);
  if (src.origin !== location.origin || !src.pathname.startsWith('/file/')) return;
  if (audio.src === src.href && !audio.paused) {
    audio.pause();
    return;
  }
  const previous = $('trial').querySelector('.sample[aria-current]');
  if (previous) {
    previous.removeAttribute('aria-current');
    const button = previous.querySelector('button');
    button.textContent = '播放';
    button.setAttribute('aria-label', '播放 ' + previous.querySelector('p').textContent);
  }
  if (row) row.setAttribute('aria-current','true');
  if (audio.src !== src.href) audio.src = src.href;
  $('audition-box').hidden = false;
  $('audition-caption').textContent = caption;
  try { await audio.play(); }
  catch (err) { if (err.name !== 'AbortError') notice('error', '无法播放此录音，请检查作品文件后重试。'); }
}
$('compare').onclick = () => listen('/file/' + state.projectId + '/reference.wav', '参考录音');
function renderSamples(s) {
  const key = s.projectId + s.updatedAt + JSON.stringify(s.previews || []);
  if (sampleKey === key) return;
  sampleKey = key;
  $('trial-pace').value = s.pace || 'normal';
  $('audition-box').hidden = true;
  $('audition').pause();
  $('detail-samples').replaceChildren();
  $('primary-samples').replaceChildren();
  const phoneSamples = new Set(['拼接试听','手机播报']);
  const samples = [...(s.previews || [])].sort((a,b) => Number(phoneSamples.has(b.group)) - Number(phoneSamples.has(a.group)));
  for (const sample of samples) {
    const row = document.createElement('div'), info = document.createElement('div'), text = document.createElement('p');
    const group = document.createElement('small'), button = document.createElement('button');
    row.className = 'sample';
    group.textContent = sample.group;
    text.textContent = sample.text;
    button.className = 'secondary';
    button.textContent = '播放';
    button.setAttribute('aria-label', '播放 ' + sample.text);
    button.onclick = () => listen(sample.url, sample.text, row);
    info.append(group, text);
    row.append(info, button);
    $(phoneSamples.has(sample.group) ? 'primary-samples' : 'detail-samples').append(row);
  }
}
function renderProjects() {
  const query = $('query').value.trim().toLocaleLowerCase(), filter = $('filter').value;
  const matches = projects.filter(p => Boolean(p.archived) === $('project-archived').checked && (p.name || '').toLocaleLowerCase().includes(query) &&
    (!filter || filter === p.status || (filter === 'busy' && active.has(p.status)) || (filter === 'resume' && p.canResume)));
  $('project-list').replaceChildren();
  for (const p of matches) {
    const row = document.createElement('div'), info = document.createElement('div'), name = document.createElement('strong');
    const label = document.createElement('p'), button = document.createElement('button');
    row.className = 'project';
    name.textContent = p.name;
    const date = p.updatedAt ? new Date(p.updatedAt * 1000).toLocaleString('zh-CN', {
      year:'numeric', month:'numeric', day:'numeric', hour:'2-digit', minute:'2-digit', hour12:false
    }) : '';
    label.className = 'hint';
    label.textContent = [state.languages?.[p.locale] || p.locale, stages[p.status] || '已保存', date].filter(Boolean).join(' · ');
    button.dataset.id = p.projectId;
    button.className = 'secondary';
    button.textContent = p.status === 'completed' ? '查看成品' : p.status === 'trial_ready' ? '查看试听' : '打开项目';
    const busyElsewhere = active.has(state.status) && p.projectId !== state.projectId;
    button.textContent = p.archived || busyElsewhere ? '查看项目' : button.textContent;
    button.setAttribute('aria-label', button.textContent + ' · ' + p.name);
    button.onclick = () => p.archived || busyElsewhere || p.status === 'completed' ? showProject(p)
      : p.projectId === state.projectId ? navigate('task') : action('open', {projectId:p.projectId});
    info.append(name, label);
    const buttons = document.createElement('div');
    buttons.className = 'buttons';
    buttons.append(button, catalogOptions('project', p.projectId, p.name, p.archived));
    row.append(info, buttons);
    $('project-list').append(row);
  }
  notice('empty', matches.length ? '' : (projects.length ? '没有匹配的作品，请更改名称或状态。' : '还没有作品。选择「新建声音」开始制作。'));
  controls();
}
$('query').oninput = $('filter').onchange = renderProjects;
$('project-archived').onchange = renderProjects;
async function loadProjects() {
  const version = ++libraryVersion;
  try {
    const response = await fetch('/api/projects');
    if (!response.ok) throw Error();
    const result = await response.json();
    if (version !== libraryVersion) return;
    projects = result.projects;
    renderProjects();
  } catch {
    if (view === 'library' && version === libraryVersion) notice('empty','作品库载入失败，请重新打开作品库。');
  }
}
function shortTime(seconds) {
  return seconds < 60 ? Math.max(1,Math.round(seconds)) + ' 秒' : Math.round(seconds / 60) + ' 分钟';
}
function renderState(s) {
  const busy = active.has(s.status);
  const ready = s.engineReady && s.ffmpegReady;
  $('engine').dataset.status = ready ? 'ready' : 'attention';
  $('engine').textContent = ready ? '本机引擎就绪' : '制作环境需配置';
  notice('connection', ready ? '' : [s.engineReady ? '' : s.engineIssue || '本地合成引擎尚未准备好。', s.ffmpegReady ? '' : '缺少 FFmpeg，请查看使用说明。'].filter(Boolean).join(' '));
  $('task-name').textContent = s.name || '当前制作';
  const readyResult = s.status === 'trial_ready' || s.status === 'completed';
  $('task-language').textContent = [s.languages?.[s.locale] || s.locale, readyResult ? stages[s.status] : (s.kind === 'trial' ? '试听项目' : '完整语音包')].filter(Boolean).join(' · ');
  document.querySelector('.progress-card').hidden = readyResult;
  $('stage').textContent = stages[s.status] || '准备制作';
  $('status').textContent = s.message || '';
  $('count').textContent = busy && s.total ? s.completed + ' / ' + s.total : '';
  $('bar').hidden = !busy;
  if (s.total && s.completed) {
    $('bar').max = s.total;
    $('bar').value = s.completed;
  } else $('bar').removeAttribute('value');
  const timing = [];
  if (busy && s.startedAt) timing.push('本次已用 ' + shortTime(Math.max(0,Date.now()/1000 - s.startedAt)));
  if (s.status === 'generating') {
    if (s.currentText) timing.push('当前片段「' + s.currentText + '」');
    if (s.estimateSeconds > 0) timing.push('生成预计还需 ' + shortTime(s.estimateSeconds));
  }
  notice('timing', timing.join(' · '));
  $('cancel').hidden = !busy || s.status === 'stopping';
  $('resume').hidden = !s.canResume;
  $('trial').hidden = s.status !== 'trial_ready';
  $('complete').hidden = s.status !== 'completed';
  if (s.status === 'trial_ready') {
    renderSamples(s);
    $('full-count').textContent = (s.fullCount || 0) + ' 个片段，已通过检查的样音会被复用。';
  } else if (s.status === 'completed') {
    notice('collection-status',s.collectionIssue || '');
    $('size').textContent = (s.bytes / 1024 / 1024).toFixed(1) + ' MB · .tfvoice';
    if ($('preview').getAttribute('src') !== s.preview) $('preview').src = s.preview;
    $('download').href = s.download;
  }
  const key = (s.projectId || '') + s.status;
  if (key !== lastProjectsKey && view === 'library') loadProjects();
  lastProjectsKey = key;
  controls();
}
async function fetchState() {
  try {
    const response = await fetch('/api/state');
    if (!response.ok) throw Error();
    const result = await response.json();
    if (view === 'task' && (state.projectId !== result.projectId || state.status !== result.status)) pauseAudio();
    connected = true;
    state = result;
    renderState(state);
    if (firstLoad) {
      firstLoad = false;
      if (state.projectId && view === 'create' && !file) navigate('task');
    }
  } catch {
    connected = false;
    $('engine').dataset.status = 'attention';
    $('engine').textContent = '工作室已断开';
    notice('connection', '无法连接本机工作室。请重新运行启动文件，页面会自动恢复连接。');
    controls();
  }
}
function poll() {
  if (!pollPromise) pollPromise = fetchState().finally(() => { pollPromise = null; });
  return pollPromise;
}
poll();
setInterval(poll, 1500);
