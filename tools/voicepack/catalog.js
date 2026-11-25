'use strict';

let packages = [], packageRequest = 0;
let customSampleUrl;
const catalogDialog = $('catalog-dialog');

function element(tag, caption, className) {
  const node = document.createElement(tag);
  if (caption) node.textContent = caption;
  if (className) node.className = className;
  return node;
}
function catalogButton(caption, handler) {
  const button = element('button', caption, 'secondary');
  button.type = 'button';
  button.onclick = handler;
  return button;
}
function catalogContent(title) {
  pauseAudio();
  $('catalog-title').textContent = title;
  $('catalog-content').replaceChildren();
  $('catalog-status').textContent = '';
  $('catalog-save').hidden = true;
  if (!catalogDialog.open) catalogDialog.showModal();
  return $('catalog-content');
}
catalogDialog.addEventListener('close', () => {
  $('catalog-content').querySelectorAll('audio').forEach(audio => audio.pause());
  $('catalog-content').replaceChildren();
  if (customSampleUrl) URL.revokeObjectURL(customSampleUrl);
  customSampleUrl = null;
});

async function catalogPost(path, body, file = false) {
  const headers = {'X-Tafeng-Token': token};
  if (!file) headers['Content-Type'] = 'application/json';
  const response = await fetch('/api/' + path, {method:'POST', headers, body:file ? body : JSON.stringify(body)});
  const result = await response.json();
  if (!response.ok) throw Error(result.error || '操作未完成，请重试。');
  return result;
}
function catalogOptions(kind, id, name, archived) {
  const button = catalogButton('整理', () => {
    const body = catalogContent('整理' + (kind === 'package' ? '语音包' : '制作项目'));
    const label = element('label', kind === 'package' ? '库内名称' : '项目名称');
    const input = element('input');
    input.maxLength = 40;
    input.value = name;
    label.append(input);
    async function edit(values) {
      const save = $('catalog-save');
      save.disabled = archive.disabled = true;
      try {
        await catalogPost('catalog-edit', {kind, id, ...values});
        catalogDialog.close();
        if (kind === 'package') await loadPackages(); else await loadProjects();
        await poll();
      } catch (error) { $('catalog-status').textContent = error.message; }
      finally { save.disabled = archive.disabled = false; }
    }
    const archive = catalogButton(archived ? '恢复到列表' : '移入归档', () => edit({archived:!archived}));
    body.append(label, archive);
    if (kind === 'project') {
      const project=projects.find(p => p.projectId === id);
      const reuse=catalogButton('用这段录音制作另一个声音', async () => {
        reuse.disabled=true;
        try {
          const response=await fetch('/file/' + id + '/reference.wav');
          if (!response.ok) throw Error('找不到这份项目的参考录音。');
          const raw=await response.blob();
          catalogDialog.close();
          navigate('create');
          $('name').value=project.name;
          $('locale').value=project.locale;
          $('ref-language').value=project.referenceLanguage || 'unspecified';
          $('ref-source').value=project.referenceSource || '';
          $('extended').checked=false;
          $('pace').value='auto';
          languageHint();
          chooseFile(new File([raw], project.name+'.wav',{type:'audio/wav'}));
          $('locale').focus();
        } catch (error) { $('catalog-status').textContent=error.message; }
        finally {reuse.disabled=false;}
      });
      body.append(reuse);
    }
    $('catalog-save').hidden = false;
    $('catalog-save').onclick = () => edit({name:input.value.trim()});
    input.onkeydown = event => { if (event.key === 'Enter') {event.preventDefault(); $('catalog-save').click();} };
  });
  button.dataset.edit = 'true';
  button.dataset.id = id;
  button.setAttribute('aria-label','整理 ' + name);
  return button;
}
function downloadLink(url) {
  const link = element('a', '导出到手机', 'button');
  link.href = url;
  link.download = '';
  return link;
}
function player(url) {
  const audio = element('audio');
  audio.controls = true;
  audio.preload = 'none';
  audio.src = url;
  return audio;
}
function showProject(project) {
  const body = catalogContent(project.name);
  if (project.status === 'completed') {
    body.append(player(project.preview),downloadLink(project.download));
    const collect = catalogButton('加入我的语音包', async () => {
      collect.disabled = true;
      try {
        const result = await catalogPost('collect', {projectId:project.projectId});
        $('catalog-status').textContent = result.added ? '已加入我的语音包' : '此版本已在成品库中';
      } catch (error) { $('catalog-status').textContent = error.message; }
      finally {collect.disabled = false;}
    });
    body.append(collect);
    if (!project.archived && !active.has(state.status)) {
      body.append(catalogButton('制作修订版', () => {
        catalogDialog.close();
        action('revise', {projectId:project.projectId});
      }));
    }
  } else if (project.previews?.length) {
    for (const preview of project.previews) body.append(element('p',preview.text), player(preview.url));
  } else body.append(element('p','制作进度已保留。完成当前任务后可继续。'));
}
function renderPackages() {
  const list = $('package-list'), query = $('pack-query').value.trim().toLowerCase();
  list.replaceChildren();
  const filtered = packages.filter(p => p.archived === $('pack-archived').checked &&
    p.name.toLowerCase().includes(query) && (!$('pack-language').value || p.locale === $('pack-language').value));
  for (const item of filtered) {
    const row = element('div', '', 'project'), info = element('div');
    const buttons = element('div','','buttons');
    const language = state.languages?.[item.locale] || item.locale;
    const base = '/packages/' + item.key + '/';
    const details = [language, '库内版本 ' + item.revision, (item.bytes / 1048576).toFixed(1) + ' MiB'];
    info.append(element('strong',item.name),element('p', details.join(' · '),'hint'));
    const preview = catalogButton('试听', () => {
      const body = catalogContent(item.name);
      const audio = player(base + 'preview');
      body.append(element('p',details.join(' · '),'hint'),
        element('p',item.previewKind === 'recorded' ? '录制的完整样句' : '包内实际片段组合的播报'), audio);
      const group = element('details'), fields = element('div','','pair'), metric = element('select'), value = element('input');
      for (const [id,title] of Object.entries({power:'功率（瓦）',heart_rate:'心率（次/分钟）',distance:'距离（公里）',speed:'均速（公里/小时）',cadence:'踏频（转/分钟）'})) metric.add(new Option(title,id));
      const alerts = {'cadence.low':'踏频偏低','cadence.high':'踏频偏高','power.battery_low':'功率计电量低','heart_rate.battery_low':'心率设备电量低'};
      for (const [id,title] of Object.entries(alerts)) metric.add(new Option(title,id));
      const label=element('label','播报内容'), number=element('label','数值');
      label.append(metric);number.append(value);
      value.type='number';value.min='0';value.max='9999';value.step='0.1';value.value='147';
      metric.onchange = () => { number.hidden = metric.value in alerts; };
      fields.append(label,number);
      const trySample = catalogButton('试听这条播报', async () => {
        trySample.disabled=true;
        $('catalog-status').textContent='正在组合播报…';
        try {
          const response=await fetch('/api/package-sample',{method:'POST',headers:{'Content-Type':'application/json','X-Tafeng-Token':token},
            body:JSON.stringify(metric.value in alerts ? {key:item.key,event:metric.value} : {key:item.key,metric:metric.value,value:value.value})});
          if (!response.ok) throw Error((await response.json()).error || '无法组合这条读数。');
          const wav=await response.blob();
          if (!audio.isConnected) return;
          if (customSampleUrl) URL.revokeObjectURL(customSampleUrl);
          customSampleUrl=URL.createObjectURL(wav);
          audio.src=customSampleUrl;
          await audio.play();
          $('catalog-status').textContent=metric.selectedOptions[0].textContent + (metric.value in alerts ? '' : ' · ' + value.value);
        } catch (error) {if (audio.isConnected) $('catalog-status').textContent=error.message;}
        finally {trySample.disabled=false;}
      });
      group.append(element('summary','试听读数或骑行提醒'),fields,trySample);
      body.append(group);
      audio.play().catch(() => {});
    });
    buttons.append(preview, downloadLink(base + 'download'), catalogOptions('package',item.key,item.name,item.archived));
    row.append(info,buttons);
    list.append(row);
  }
  notice('pack-empty', filtered.length ? '' : packages.length ? '没有匹配的语音包。' : '制作完成后会自动出现在这里。也可以加入已有的 .tfvoice 文件。');
}
async function loadPackages() {
  const request = ++packageRequest;
  try {
    const response = await fetch('/api/packages');
    if (!response.ok) throw Error();
    const result = await response.json();
    if (request !== packageRequest) return;
    packages = result.packages;
    const languages = $('pack-language'), selected = languages.value;
    languages.replaceChildren(new Option('全部语言',''));
    [...new Set(packages.map(p => p.locale))].sort().forEach(tag => languages.add(new Option(state.languages?.[tag] || tag,tag)));
    if ([...languages.options].some(o => o.value === selected)) languages.value = selected;
    renderPackages();
  } catch { notice('pack-feedback','无法读取成品库，请重新打开。'); }
}
$('pack-query').oninput = $('pack-language').onchange = $('pack-archived').onchange = renderPackages;
$('import-pack').onclick = () => $('pack-file').click();
$('pack-file').onchange = async event => {
  const file = event.target.files[0];
  event.target.value = '';
  if (!file) return;
  if (!file.name.toLowerCase().endsWith('.tfvoice') || file.size > 256 * 1048576) {
    notice('pack-feedback','请选择 256 MB 以内的 .tfvoice 文件。');return;
  }
  $('import-pack').disabled = true;
  notice('pack-feedback','正在检查声音片段…');
  try {
    const result = await catalogPost('import-package', file, true);
    notice('pack-feedback',result.added ? '已加入「' + result.package.name + '」' : '此版本已在成品库中');
    $('pack-archived').checked = result.package.archived;
    $('pack-query').value = $('pack-language').value = '';
    await loadPackages();
  } catch (error) { notice('pack-feedback',error.message); }
  finally { $('import-pack').disabled = false; }
};
