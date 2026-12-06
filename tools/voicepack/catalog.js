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
      const readings = {power:'功率（瓦）',heart_rate:'心率（次/分钟）',distance:'距离（公里）',speed:'均速（公里/小时）',cadence:'踏频（转/分钟）',duration:'骑行时长（分钟）'};
      const examples = {power:150,heart_rate:140,distance:5,speed:25,cadence:80,duration:10};
      function choices(title, options) {
        const section = element('optgroup'); section.label = title;
        for (const [id,caption] of Object.entries(options)) section.append(new Option(caption,id));
        metric.append(section);
      }
      choices('里程播报',readings);
      choices('骑行状态',{'ride.started':'开始骑行','ride.paused':'暂停骑行','ride.resumed':'继续骑行','ride.finished':'结束骑行',lap:'计圈'});
      choices('设备断开',{'power.disconnected':'功率计断开','heart_rate.disconnected':'心率设备断开'});
      choices('个人赛段',{'segment.start':'赛段开始','segment.finish':'赛段完成','segment.interrupted':'赛段计时中断'});
      choices('踏频提醒',{'cadence.low':'踏频偏低','cadence.high':'踏频偏高'});
      choices('设备电量',{'power.battery_low':'功率计电量低','heart_rate.battery_low':'心率设备电量低'});
      const turns={'nav.straight':'直行','nav.left':'左转','nav.right':'右转','nav.bend_left':'沿路左弯','nav.bend_right':'沿路右弯',
        'nav.sharp_left':'向左急转','nav.sharp_right':'向右急转',
        'nav.uturn':'掉头','nav.fork_left':'岔路靠左','nav.fork_right':'岔路靠右','nav.roundabout':'进入环岛',
        'nav.roundabout_numbered':'进入环岛并选择出口','nav.exit_roundabout':'驶出环岛'};
      choices('路书导航',{'nav.joined':'首次进入路线',...turns,'nav.offroute':'已偏离路线','nav.further':'提醒返回原路线','nav.rejoin':'回到路线','nav.arrived':'到达终点'});
      const label=element('label','播报内容'), number=element('label','数值');
      const transcript=element('p','','hint');
      transcript.setAttribute('aria-live','polite');
      let promptList, pending=false, selection=0;
      label.append(metric);number.append(value);
      value.type='number';value.max='9999';
      const exitLabel=element('label','第几个出口'), exitNumber=document.createElement('input');
      exitNumber.type='number';exitNumber.min='1';exitNumber.max='30';exitNumber.step='1';exitNumber.value='3';exitLabel.append(exitNumber);
      metric.onchange = () => {
        const turn = metric.value in turns;
        exitLabel.hidden = metric.value !== 'nav.roundabout_numbered';
        const duration = metric.value === 'duration';
        number.hidden = !(metric.value in readings) && !turn;
        number.firstChild.textContent = turn ? '距路口（米，可留空）' : duration ? '时长（整分钟）' : '数值';
        value.step = turn || duration ? '1' : '0.1';
        value.min = turn ? '1' : '0';
        value.required = metric.value in readings;
        value.value = turn ? '80' : String(examples[metric.value] ?? '');
        selection++;
        refreshText();
      };
      fields.append(label,number,exitLabel);
      const trySample = catalogButton('试听这条播报', async () => {
        if (!number.hidden && !value.reportValidity()) return;
        if (!exitLabel.hidden && (!exitNumber.value || !exitNumber.reportValidity())) return;
        const choice=exitLabel.hidden ? metric.value : 'nav.roundabout_'+exitNumber.value, amount=value.value,
          caption=exitLabel.hidden ? metric.selectedOptions[0].textContent : '环岛第'+exitNumber.value+'个出口';
        const reading=choice in readings;
        const request=selection;
        pending=true;trySample.disabled=true;
        $('catalog-status').textContent='正在组合播报…';
        try {
          const response=await fetch('/api/package-sample',{method:'POST',headers:{'Content-Type':'application/json','X-Tafeng-Token':token},
            body:JSON.stringify(reading ? {key:item.key,metric:choice,value:amount} : {key:item.key,event:choice,value:amount})});
          if (!response.ok) throw Error((await response.json()).error || '无法组合这条读数。');
          const wav=await response.blob();
          if (!audio.isConnected || request!==selection) return;
          if (customSampleUrl) URL.revokeObjectURL(customSampleUrl);
          customSampleUrl=URL.createObjectURL(wav);
          audio.src=customSampleUrl;
          await audio.play();
          if (audio.isConnected && request===selection) $('catalog-status').textContent=caption + (reading ? ' · ' + amount : '');
        } catch (error) {if (audio.isConnected && request===selection) $('catalog-status').textContent=error.message;}
        finally {
          pending=false;
          if (audio.isConnected && request!==selection) $('catalog-status').textContent='';
          refreshText();
        }
      });
      function refreshText() {
        if (!promptList) return;
        const {coverage,texts}=promptList;
        const event=exitLabel.hidden ? metric.value : 'nav.roundabout_'+exitNumber.value;
        const reading=event in readings;
        const covered=reading ? coverage.metrics.includes(event) : coverage.events.includes(event);
        trySample.disabled=pending || !covered;
        const amount=value.value;
        const phrase=reading ? texts['phrase.'+event+'.'+amount.replace('.','_')] :
          texts['phrase.'+event+'.'+amount];
        const action=texts['event.'+event];
        const ahead=amount && (event in turns || event.startsWith('nav.roundabout_'));
        const distance=texts['phrase.nav.ahead.'+amount];
        transcript.textContent=!covered ? '当前版本未收录这项播报。' :
          phrase || (reading ? '按输入的读数组合包内录音。' :
            ahead ? (distance && action ? distance+' · '+action : '按距离组合包内录音。') : action || '');
      }
      metric.onchange();
      value.oninput=exitNumber.oninput=()=>{selection++;refreshText();};
      group.append(element('summary','试听读数或骑行提醒'),fields,transcript,trySample);
      body.append(group);
      fetch(base+'prompts').then(response=>{
        if (!response.ok) throw Error();
        return response.json();
      }).then(prompts=>{
        if (!audio.isConnected) return;
        promptList=prompts;
        for (const option of metric.options) {
          const id=option.value;
          const covered=id in readings ? prompts.coverage.metrics.includes(id) :
            id==='nav.roundabout_numbered' ? prompts.coverage.events.some(e=>/^nav\.roundabout_\d+$/.test(e)) :
            prompts.coverage.events.includes(id);
          if (!covered) option.textContent+='（未收录）';
        }
        refreshText();
      }).catch(()=>{ if(audio.isConnected) transcript.textContent='暂时无法读取包内台词。'; });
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
