'use strict';

const $ = selector => document.querySelector(selector);
const moods = ['', '喜', '怒', '忧', '思', '悲', '恐', '惊'];
const cdn = location.origin + '/markdown/vendor';
const preview = {
    markdown:{sanitize:true, footnotes:true, toc:true, mark:true, gfmAutoLink:true},
    theme:{current:'light',path:cdn+'/dist/css/content-theme'},
    math:{engine:'KaTeX'}, hljs:{enable:true,style:'github'}, render:{media:{enable:false}}, actions:[]
};
let state = null, page = 'notes', book = null, selected = null, draft = null, mode = 'ir';
let editor = null, readBody = null, timer, dirty = false, generation = 0, focusMode = false;
let query = '', mood = '', media = '', toastTimer;
let saveTail = Promise.resolve();

function node(tag, attrs, ...children) {
    const element = document.createElement(tag);
    for (const [key,value] of Object.entries(attrs || {})) {
        if (key.startsWith('on')) element.addEventListener(key.slice(2),value);
        else if (key === 'class') element.className=value;
        else if (key in element) element[key]=value;
        else element.setAttribute(key,value);
    }
    element.append(...children.flat().filter(x=>x!==null && x!==undefined));
    return element;
}
const button = (label,action,css='') => node('button',{type:'button',class:css,onclick:()=>run(action)},label);
const input = (name,type='text',value='') => node('input',{name,type,value,autocomplete:'off'});
const label = (caption,field) => node('label',{class:'label'},caption,field);
const line = (...children) => node('div',{class:'inline'},children);
const title = (item,empty='未命名') => item?.title.trim() || empty;

async function api(action,payload) {
    const result = await window.journal.call(action,payload);
    if (result.error) throw Error(result.error);
    return result.value;
}
function run(action) { return Promise.resolve().then(action).catch(error=>toast(error.message || '操作失败')); }
function toast(message) {
    $('#toast').textContent=message; $('#toast').hidden=false;
    clearTimeout(toastTimer); toastTimer=setTimeout(()=>$('#toast').hidden=true,3500);
}
function modal(heading,fields,submit,action,intro='') {
    const d=$('#dialog'); if(d.open)d.close();
    const failure=node('div',{class:'error','aria-live':'polite'});
    const go=node('button',{type:'submit',class:'primary'},submit);
    const form=node('form',{onsubmit:async event=>{
        event.preventDefault();go.disabled=true;failure.textContent='';
        try {
            const result=await action(Object.fromEntries(new FormData(form)));
            if (result!==false && d.open && d.contains(form))d.close();
        } catch(error) {failure.textContent=error.message;}
        finally {go.disabled=false;}
    }},node('h2',{},heading),intro?node('p',{},intro):null,fields,failure,
        line(go,button('取消',()=>d.close(),'ghost')));
    d.replaceChildren(form);d.showModal();
}
function info(heading,message) {
    const d=$('#dialog'); if(d.open)d.close();
    d.replaceChildren(node('h2',{},heading),node('p',{style:'white-space: pre-line'},message),node('br',{}),button('关闭',()=>d.close(),'primary'));
    d.showModal();
}

function login() {
    generation++;editor=null;readBody=null;draft=null;selected=null;state=null;book=null;dirty=false;
    clearTimeout(timer);$('#dialog').close();$('#dialog').replaceChildren();
    document.querySelector('#custom-font')?.remove();
    const user=input('user'), password=input('password','password');
    user.autofocus=true;
    const error=node('div',{class:'login-error','aria-live':'polite'});
    const submit=node('button',{type:'submit',class:'primary'},'登录');
    const form=node('form',{class:'login-form',onsubmit:async event=>{
        event.preventDefault(); submit.disabled=true;error.textContent='';
        try {await api('login',{user:user.value,password:password.value}); await openVault();}
        catch(problem){error.textContent=problem.message;}
        finally{password.value='';submit.disabled=false;}
    }},node('h2',{},'登录记录空间'),label('用户名或恢复邮箱',user),label('密码',password),submit,error,
        node('div',{class:'login-options'},button('注册本机账号',register,'ghost'),button('忘记密码',recover,'ghost')));
    $('#mount').replaceChildren(node('main',{class:'lock'},
        node('section',{class:'lock-art'},node('div',{class:'mark'},'卷'),node('h1',{},'心事卷轴'),node('p',{},'日记与个人写作')),
        node('section',{class:'login-wrap'},form)));
    user.focus();
}
function register() {
    modal('注册本机账号',[label('用户名',input('user')),label('密码（至少 8 个字符）',input('password','password'))],
        '创建账号',async values=>{await api('register',values);await openVault();});
}
function recover() {
    modal('重设账号密码',[label('绑定邮箱',input('email','email')),label('恢复密钥',input('recovery')),
        label('新密码',input('next','password'))],'重设密码',
    async values=>{await api('recover',values);toast('密码已更新，请使用新密码登录');});
}
async function openVault() {state=await api('data');page='notes';query='';mood='';media='';applyFont();render();if(!state.syncBackupFolder)backupFolderPrompt();}
function applyFont() {
    const a=state.appearance;
    let custom=$('#custom-font');
    if (a.font==='custom' && a.custom && !custom) {
        custom=node('style',{id:'custom-font'},'@font-face{font-family:AccountFont;src:url(data:font/ttf;base64,'+a.custom+')}');
        document.head.append(custom);
    }
    document.documentElement.style.setProperty('--body-font',
        ({system:'"Microsoft YaHei UI",sans-serif',serif:'SimSun,serif',mono:'Consolas,monospace',custom:'AccountFont,sans-serif'})[a.font]);
    document.documentElement.style.setProperty('--body-size',a.size+'px');
}

function render() {
    generation++;editor=null;readBody=null;
    const nav=node('nav',{class:'nav'},node('div',{class:'brand'},node('span',{class:'mark'},'卷'),'心事卷轴'));
    for(const [key,name] of [['notes','记录'],['writing','写作'],['photos','照片'],['songs','歌曲'],['trash','回收站'],['settings','设置']]) {
        nav.append(button(name,()=>go(key),key===page?'active':''));
    }
    nav.append(node('div',{class:'spacer'}),node('div',{class:'account',title:state.account.name},state.account.name),
        button('退出登录',async()=>{await flush();await api('signout');login();}));
    const list=node('aside',{class:'list'});
    const display=node('main',{class:'content'});
    $('#mount').replaceChildren(node('div',{class:focusMode?'shell focused':'shell',id:'shell'},nav,list,display));
    const listHead=node('header',{class:'list-head'});
    list.append(listHead,node('div',{class:'list-items'}));
    if(page==='settings') {
        listHead.append(node('h2',{},'设置'));renderSettings(display);return;
    }
    const caption=page==='writing'?(book?title(get(book),'作品'):'作品库'):
        ({notes:'记录',photos:'照片记录',songs:'歌曲记录',trash:'回收站'})[page];
    listHead.append(node('h2',{},caption));
    if(page==='writing') {
        listHead.append(book ? line(button('返回作品库',async()=>{await flush();book=null;selectLocal(null);}),
            button('＋ 新建章节',()=>createWriting('chapter'),'primary')) : button('＋ 新建作品',()=>createWriting('book'),'primary'));
        if(book)listHead.append(line(button('导入文稿',importChapter),button('作品选项',bookOptions)));
    } else if(page!=='trash') listHead.append(button('＋ 写记录',newDiary,'primary'));
    const search=input('search','search',query);
    search.placeholder=page==='writing'?(book?'搜索章节':'搜索作品'):'搜索标题、正文或歌曲';
    search.setAttribute('aria-label',search.placeholder);
    search.addEventListener('input',()=>{query=search.value;renderList();});
    listHead.append(search);
    if(page==='notes') {
        const m=node('select',{title:'按情绪筛选'},moods.map(x=>node('option',{value:x},x||'全部情绪')));
        const filter=node('select',{title:'按内容筛选'},[['','全部内容'],['photo','有照片'],['song','有关联歌曲']]
            .map(([value,caption])=>node('option',{value},caption)));
        m.value=mood;filter.value=media;
        m.addEventListener('change',()=>{mood=m.value;renderList();});
        filter.addEventListener('change',()=>{media=filter.value;renderList();});
        listHead.append(line(m,filter));
    }
    renderList();renderDocument(display);
}
function get(id){return state.notes.find(x=>x.id===id);}
function sections(){return state.notes.filter(x=>x.kind==='chapter' && x.parent===book && x.state===0)
    .sort((a,b)=>a.position-b.position || a.id.localeCompare(b.id));}
function selectLocal(item,newMode='ir'){
    selected=item?.id || null;draft=item?{...item}:null;mode=newMode;dirty=false;render();
}
async function go(key){
    await flush();page=key;query='';if(key!=='writing')book=null;selectLocal(null);
}
function renderList(){
    const items=$('.list-items'); if(!items)return;
    const needle=query.toLowerCase().trim();
    let rows;
    if(page==='writing') rows=book?sections():state.notes.filter(x=>x.kind==='book' && x.state===0).sort((a,b)=>b.updated-a.updated);
    else rows=state.notes.filter(x=>x.kind==='note' && x.state===(page==='trash'?1:0) &&
        (page!=='photos'||x.photo) && (page!=='songs'||x.song) &&
        (page!=='notes'||((!mood||x.mood===mood)&&(!media||x[media])))).sort((a,b)=>b.created-a.created);
    items.replaceChildren();
    for(const row of rows.filter(x=>[x.title,x.body,x.song].some(v=>v.toLowerCase().includes(needle)))) {
        const meta=row.kind==='book' ? state.notes.filter(x=>x.kind==='chapter'&&x.parent===row.id&&x.state===0).length+' 章':
            row.kind==='chapter'?'第 '+row.position+' 章':new Date(row.created).toLocaleDateString('zh-CN')+
            (row.mood?' · '+row.mood:'')+(row.song?' · '+row.song:'');
        items.append(node('button',{type:'button',class:'list-item'+(selected===row.id?' active':''),
            onclick:()=>run(async()=>{await flush();if(row.kind==='book'){book=row.id;query='';selectLocal(sections()[0]||null,'preview');}
                else selectLocal(get(row.id),row.state===1||row.kind==='chapter'?'preview':'ir');})},
            node('strong',{},title(row)),node('small',{},meta)));
    }
    if(!items.childElementCount) items.append(node('p',{class:'empty'},needle?'没有匹配的内容':'暂无内容'));
}
function blank(kind,parent='',position=0){
    return {id:crypto.randomUUID(),kind,parent,position,title:'',body:'',mood:'',song:'',photo:null,state:0};
}
async function update(rows){
    const written=await api('put',rows);
    for(const item of written) {
        const index=state.notes.findIndex(x=>x.id===item.id);
        if(index<0)state.notes.push(item);else state.notes[index]=item;
    }
    return written;
}
async function newDiary(){await flush();page='notes';query='';selectLocal(blank('note'));}
function createWriting(kind){
    modal(kind==='book'?'新建作品':'新建章节',[label(kind==='book'?'作品标题':'章节标题',input('title'))],
        '创建',async p=>{
            await flush();const name=p.title.trim();if(!name||name.length>120)throw Error('请输入 1 至 120 个字符的标题');
            const item=blank(kind,kind==='chapter'?book:'',kind==='chapter'?(sections().at(-1)?.position||0)+1:0);
            item.title=name;const [saved]=await update([item]);
            if(kind==='book'){book=saved.id;query='';selectLocal(null);}
            else selectLocal(saved);
        });
}
async function importChapter(){
    await flush();const result=await api('importText');if(!result)return;
    const [saved]=await update([{...blank('chapter',book,(sections().at(-1)?.position||0)+1),...result}]);
    selectLocal(saved);
}
function writingExport(id,whole){
    const options=[['txt','TXT 纯文本'],['md','Markdown 文本'],['epub','EPUB 电子书'],['pdf','PDF 文档'],['docx','Word 文档']];
    const format=node('select',{name:'format'},options.map(([value,caption])=>node('option',{value},caption)));
    format.value=whole?'epub':'md';
    modal(whole?'导出整部作品':'导出本章',[label('文件格式',format)],'选择保存位置',async p=>{
        await flush();
        if(await api('exportWriting',{id,format:p.format}))toast('文稿已导出');
        else return false;
    },whole?'EPUB 包含可跳转的章节目录。':'');
}
async function bookOptions(){
    await flush();
    const original=get(book);
    const d=$('#dialog');if(d.open)d.close();
    d.replaceChildren(node('h2',{},title(original)),node('br',{}),line(
        button('重命名作品',()=>modal('重命名作品',[label('作品标题',input('title','text',original.title))],'保存',async p=>{
            if(!p.title.trim())throw Error('请输入标题');await update([{...original,title:p.title.trim()}]);render();
        })),
        button('导出整部作品',()=>writingExport(original.id,true)),
        button('删除作品',()=>confirm('删除作品与所有章节？',async()=>{
            await update([original,...sections()].map(tombstone));book=null;selectLocal(null);
        }),'danger'),button('取消',()=>d.close(),'ghost')));
    d.showModal();
}
function tombstone(item){return {...item,state:2,title:'',body:'',song:'',mood:'',photo:null};}
function confirm(text,action){modal(text,[],'确认',action);}
function renderDocument(display){
    if(!draft){
        display.append(node('div',{class:'empty main'},node('h2',{},page==='writing'?(book?'开始写作':'选择一部作品'):'选择一条记录'),
            node('p',{},page==='writing'?(book?'新建章节，或导入已有 Markdown 文稿。':'选择作品即可查看目录和正文。'):'从左侧列表打开，或新建一条记录。')));return;
    }
    const editable=draft.state===0;
    const head=node('header',{class:'doc-head'});
    const name=input('title','text',draft.title);
    name.placeholder=draft.kind==='chapter'?'章节标题':'记录标题';name.maxLength=120;name.readOnly=!editable;
    name.setAttribute('aria-label',name.placeholder);
    name.addEventListener('input',()=>{draft.title=name.value;markDirty();});
    head.append(name);
    const meta=node('small',{},draft.kind==='chapter'?'第 '+draft.position+' 章':(draft.created?new Date(draft.created).toLocaleString('zh-CN'):'今天'));
    const options=draft.kind==='chapter'?line(button('上移',()=>move(-1)),button('下移',()=>move(1)),
        button('导出本章',()=>writingExport(draft.id,false)),
        button('删除章节',()=>confirm('删除这一章？',async()=>{await flush();await update([tombstone(draft)]);selectLocal(sections()[0]||null,'preview');}),'danger')):
        draft.state===1 ? line(button('恢复',async()=>{await update([{...draft,state:0}]);selectLocal(null);}),
            button('彻底删除',()=>confirm('永久删除这条记录？',async()=>{await update([tombstone(draft)]);selectLocal(null);}), 'danger')):
            line(button('移入回收站',()=>confirm('移入回收站？',async()=>{await flush();await update([{...draft,state:1}]);selectLocal(null);}), 'danger'));
    head.append(line(meta,options));display.append(head);
    const bar=node('div',{class:'modebar'});
    for(const [key,caption] of [['ir','即时渲染'],['source','源码'],['sv','分屏'],['preview','预览']]){
        if(editable||key==='preview')bar.append(button(caption,async()=>{if(mode!==key){await flush();mode=key;render();}},mode===key?'current':'ghost'));
    }
    bar.append(node('span',{class:'flex'}),editable?markdownButton('语法提示','help',help,'ghost'):null,
        button(focusMode?'退出全屏':'正文全屏',toggleFocus,'ghost focus-toggle'));
    display.append(bar);
    if(draft.kind==='note')display.append(details(editable));
    const host=node('div',{class:'editor-host',id:'editor-host'});
    display.append(host,node('footer',{class:'status'},node('span',{id:'count'},draft.body.length+' 字符'),
        node('span',{id:'save-state'},dirty?'待保存':get(draft.id)?'已保存':'新记录')));
    renderBody(host,editable?mode:'preview');
}
function details(editable){
    const drop=node('details',{},node('summary',{},'记录详情'));
    const moodInput=node('select',{disabled:!editable},moods.map(x=>node('option',{value:x},x||'未选情绪')));
    moodInput.value=draft.mood;moodInput.setAttribute('aria-label','情绪');
    moodInput.onchange=()=>{draft.mood=moodInput.value;markDirty();};
    const song=input('song','text',draft.song);song.placeholder='关联歌曲';song.maxLength=240;song.readOnly=!editable;
    song.setAttribute('aria-label','关联歌曲');song.oninput=()=>{draft.song=song.value;markDirty();};
    const photo=node('img',{class:'photo',alt:'记录照片',hidden:!draft.photo});
    if(draft.photo)photo.src='data:image/jpeg;base64,'+draft.photo;
    const setPhoto=value=>{draft.photo=value;photo.hidden=!value;if(value)photo.src='data:image/jpeg;base64,'+value;else photo.removeAttribute('src');markDirty();};
    drop.append(line(moodInput,song,editable?button('选照片',async()=>{const value=await api('photo');if(value)setPhoto(value);}):null,
        editable?button('移除照片',()=>{if(draft.photo)setPhoto(null);},'ghost'):null),photo);
    return drop;
}
function renderBody(host,choice){
    const stamp=generation, maximum=draft.kind==='chapter'?180000:24000;
    if(choice==='source'){
        const field=node('textarea',{value:draft.body,maxLength:maximum,placeholder:'输入 Markdown','aria-label':'Markdown 源码'});
        field.style.cssText='height:100%;width:100%;resize:none;border:0;padding:24px 30px';
        field.oninput=()=>accept(field.value,maximum);host.append(field);readBody=()=>field.value;return;
    }
    if(choice==='preview'){
        const outlet=node('article',{});host.append(node('div',{class:'reading'},outlet));
        if(!draft.body.trim()){outlet.append(node('p',{class:'empty'},'暂无正文'));return;}
        outlet.addEventListener('click',event=>{
            const link=event.target.closest('a[href]');
            if(link){
                event.preventDefault();const href=link.getAttribute('href');
                if(href.startsWith('#')){try{document.getElementById(decodeURIComponent(href.slice(1)))?.scrollIntoView();}catch{}}
            }
        });
        Vditor.preview(outlet,draft.body,{...preview,cdn,lang:'zh_CN',icon:'material',anchor:0})
            .catch(()=>{if(stamp===generation)outlet.replaceChildren(node('pre',{},draft.body));});
        return;
    }
    const mount=node('div',{id:'vditor-editor'});host.append(mount);
    let canonical;
    const current=new Vditor(mount,{
        value:draft.body, mode:choice, cdn,lang:'zh_CN',icon:'material',height:'100%',minHeight:0,
        cache:{enable:false},placeholder:'写下正文',preview:choice==='sv'?{...preview,mode:'both'}:preview,
        link:{isOpen:false},image:{isPreview:false},undoDelay:120,
        toolbar:['headings','bold','italic','strike','line','quote','list','ordered-list','check','table','code','inline-code','link','undo','redo'],
        after:()=>{
            if(stamp!==generation)return;
            canonical=current.getValue();editor=current;readBody=()=>current.getValue()===canonical?draft.body:current.getValue();
        },
        input:value=>{
            if(stamp!==generation||canonical===undefined||value===canonical)return;
            if(value.length>maximum){current.setValue(draft.body);toast('已达到正文长度上限');return;}
            canonical=value;accept(value,maximum);
        }
    });
}
function accept(value,max){if(value.length<=max&&value!==draft.body){draft.body=value;markDirty();}}
function markDirty(){
    dirty=true;const count=$('#count'), status=$('#save-state');
    if(count)count.textContent=draft.body.length+' 字符';if(status)status.textContent='待保存';
    clearTimeout(timer);timer=setTimeout(()=>run(flush),350);
}
async function flush(){
    clearTimeout(timer);if(!draft||draft.state!==0)return saveTail;
    if(readBody){
        const value=readBody();if(value!==draft.body && value.length<=(draft.kind==='chapter'?180000:24000)){draft.body=value;dirty=true;}
    }
    if(!dirty)return saveTail;
    if(!get(draft.id)&&!(draft.title||draft.body||draft.photo||draft.song||draft.mood)){dirty=false;return saveTail;}
    const saving={...draft}, stamp=generation;dirty=false;
    const writing=saveTail.catch(()=>{}).then(()=>update([saving]));
    saveTail=writing;
    try{
        await writing;
        if(stamp===generation&&$('#save-state')&&!dirty)$('#save-state').textContent='已保存';
        if(stamp===generation)renderList();
    }catch(error){if(stamp===generation)dirty=true;throw error;}
}
async function move(step){
    await flush();const chapters=sections(),i=chapters.findIndex(x=>x.id===draft.id),other=chapters[i+step];
    if(!other)return toast('已到目录边界');
    const current=chapters[i];
    await update([{...current,position:other.position},{...other,position:current.position}]);
    selectLocal(get(current.id),mode);
}
async function toggleFocus(){
    if(!draft)return;
    focusMode=!focusMode;
    $('#shell').classList.toggle('focused',focusMode);$('.focus-toggle').textContent=focusMode?'退出全屏':'正文全屏';
    await api('fullscreen',focusMode);
}
function markdownButton(caption,command,action,css){
    const control=button(caption,action,css);
    const binding=state.markdownShortcuts?.[command];
    if(binding){
        control.title=caption+'（'+binding+'）';
        control.setAttribute('aria-keyshortcuts',binding.replace(/^Ctrl/,'Control'));
    }
    return control;
}
async function insertExample(value){
    if(draft?.state!==0)return;
    const maximum=draft.kind==='chapter'?180000:24000;
    const snippet='\n\n'+value+'\n\n';
    const box=$('.editor-host textarea');
    if(box){
        const {selectionStart,selectionEnd}=box;
        if(box.value.length-selectionEnd+selectionStart+snippet.length>maximum)
            return toast('插入后将超过正文长度上限');
        box.setRangeText(snippet,selectionStart,selectionEnd,'end');
        box.dispatchEvent(new Event('input'));
        box.focus();
    }else if(editor){
        const before=editor.getValue();
        editor.insertMD(snippet);
        const after=editor.getValue();
        if(after.length>maximum){
            editor.setValue(before);
            return toast('插入后将超过正文长度上限');
        }
        if(after!==before)accept(after,maximum);
        editor.focus();
    }else if(mode==='preview'){
        const after=draft.body+(draft.body?'\n\n':'')+value;
        if(after.length>maximum)return toast('插入后将超过正文长度上限');
        accept(after,maximum);
        await flush();mode='ir';render();
    }else toast('编辑器正在加载，请稍后再试');
}
function help(){
    const d=$('#dialog');if(d.open)d.close();
    const rows=markdownShortcuts.examples.map(([id,name,value])=>node('div',{class:'hint'},line(node('strong',{},name),markdownButton('插入',id,()=>{
        d.close();
        return insertExample(value);
    })),node('pre',{},value)));
    d.replaceChildren(node('h2',{},'Markdown 语法速查'),node('div',{},rows),
        button('关闭',()=>d.close(),'ghost'));d.showModal();
}
function shortcutSettings(){
    const command=node('select',{'aria-label':'Markdown 命令'});
    const refresh=selected=>{
        command.replaceChildren(...Array.from(markdownShortcuts.commands,([id,caption])=>
            node('option',{value:id},caption+' · '+(state.markdownShortcuts?.[id]||'未设置'))));
        command.value=selected;
    };
    refresh('help');
    return node('section',{},node('h3',{},'Markdown 快捷键'),line(command,button('修改快捷键',()=>{
        const id=command.value;
        const field=input('accelerator','text',state.markdownShortcuts?.[id]||'');
        field.placeholder='例如 Ctrl+Alt+M';field.maxLength=60;field.spellcheck=false;
        field.autofocus=true;
        field.addEventListener('keydown',event=>{
            const binding=markdownShortcuts.fromEvent(event);
            if(!binding)return;
            event.preventDefault();
            event.stopPropagation();
            if(!event.repeat)field.value=binding;
        });
        modal(markdownShortcuts.commands.get(id),[label('快捷键',field)],'保存',async p=>{
            state.markdownShortcuts=await api('markdownShortcut',{command:id,accelerator:p.accelerator});
            refresh(id);
        },'直接按下组合键，或用 + 手动输入按键名称。清空输入框并保存即可取消绑定。');
    })));
}
function renderSettings(display){
    const vaultSettings=node('section',{},node('h3',{},'账号与恢复'),
        node('p',{},state.account.bound?'已绑定恢复邮箱':'尚未绑定恢复邮箱'),line(
        button(state.account.bound?'更换恢复邮箱':'绑定恢复邮箱',()=>modal('绑定恢复邮箱',[
            label('邮箱地址',input('email','email')),label('当前密码',input('password','password'))],
            '生成恢复密钥',async p=>{
                const recoveryKey=await api('bind',p);state=await api('data');render();
                info('保存恢复密钥','请单独记下此密钥。找回密码需要同时输入绑定邮箱和这串密钥。 '+recoveryKey);
            })),
        button('修改密码',()=>modal('修改密码',[label('绑定邮箱',input('email','email')),
            label('当前密码',input('password','password')),label('新密码',input('next','password'))],
            '修改',async p=>{await api('change',p);toast('密码已更新');}))));
    const font=node('select',{'aria-label':'正文字体'},[['system','系统字体'],['serif','衬线'],['mono','等宽'],['custom',state.appearance.label||'导入字体']]
        .map(([value,caption])=>node('option',{value,disabled:value==='custom'&&!state.appearance.custom},caption)));
    font.value=state.appearance.font;
    const size=node('input',{type:'number',min:14,max:30,value:state.appearance.size,'aria-label':'正文字号'});
    const appearance=node('section',{},node('h3',{},'字体与排版'),line(font,size,button('应用',async()=>{
        await api('appearance',{font:font.value,size:Number(size.value)});state=await api('data');applyFont();toast('排版已更新');
    }),button('导入字体',async()=>{
        const result=await api('font');if(result){state.appearance=result;$('#custom-font')?.remove();applyFont();render();}
    })));
    const backups=node('section',{},node('h3',{},'备份与同步'),
        node('p',{},'下载前会在本机保存加密备份。'),
        line(button('导出加密备份',()=>backup(false)),button('导入备份',()=>backup(true)),button('本机备份目录',backupFolderPrompt)),
        line(...Object.entries(syncNames).map(([provider,name])=>button(name,()=>syncPanel(provider)))));
    display.append(node('div',{class:'settings'},node('h2',{},'设置'),vaultSettings,appearance,shortcutSettings(),backups,
        node('section',{},node('h3',{},'关于'),node('p',{},'心事卷轴 1.4.4 · Windows x64'))));
}
function backup(importing){
    modal(importing?'导入备份':'导出加密备份',[label(importing?'备份密码':'备份密码（12 至 128 字符）',input('password','password'))],
        importing?'选择备份文件':'选择保存位置',async p=>{
            const result=await api(importing?'importBackup':'exportBackup',p);
            if(importing&&result!==null){state=await api('data');render();toast('合并 '+result+' 条记录');}
            if(!importing&&result)toast('备份已保存');
        },importing?'使用导出该 .emov 时设置的密码。':'备份密码独立于账号密码，请妥善保存。');
}
const syncNames={dav:'WebDAV',onedrive:'OneDrive',google:'Google 云盘',other:'其他同步目录'};

function syncDialog(title,detail,buttons) {
    const d=$('#dialog');
    if(d.open)d.close();
    d.replaceChildren(node('h2',{},title),node('p',{style:'white-space: pre-line'},detail),line(...buttons));
    d.showModal();
    return d;
}
function backupFolderPrompt() {
    syncDialog('设置下载前的本机备份目录',state.syncBackupFolder || '请选择保存下载前加密备份的本机目录。',[
        button('选择本机目录',async()=>{
            try {
                const folder=await api('syncPickBackup');
                if(folder){state.syncBackupFolder=folder;info('备份目录已保存',folder);}
            } catch(error){info('设置失败',error.message);}
        },'primary'),
        button('稍后',()=>$('#dialog').close())
    ]);
}
async function syncPanel(provider) {
    const config=await api('syncSettings',provider);
    const name=syncNames[provider];
    const ready=provider==='dav'?config.url:provider==='other'?config.folder:config.authorized;
    const detail=(ready?'已连接'+(typeof ready==='string'?' · '+ready:''):'请先设置连接')+
        '\n本机备份目录：'+(config.backupFolder || '尚未设置');
    const buttons=[button(provider==='dav'?'连接设置':provider==='other'?'选择同步目录':'浏览器登录',
        ()=>configureSync(provider,config)),button('本机备份目录',backupFolderPrompt)];
    if(ready)buttons.push(button('上传',()=>transferSync(provider,'upload',config)),
        button('下载',()=>transferSync(provider,'download',config)));
    if(config.authorized)buttons.push(button('断开连接',async()=>{
        await api('syncDisconnect',provider);await syncPanel(provider);
    }));
    if(provider==='other')for(const legacy of ['onedrive','google']){
        const folder=config.legacyFolders?.[legacy];
        if(folder&&folder!==config.folder)buttons.push(button('选择旧 '+syncNames[legacy]+' 目录',()=>
            configureSync(provider,{...config,folder})));
    }
    buttons.push(button('关闭',()=>$('#dialog').close()));
    syncDialog(name+'同步',detail,buttons);
}
async function configureSync(provider,config) {
    const name=syncNames[provider];
    if(provider==='dav'){
        modal('WebDAV 连接设置',[
            label('HTTPS 目录地址',input('url','url',config.url)),
            label('WebDAV 用户名',input('user','text',config.user)),
            label('WebDAV 密码（留空沿用原连接密码）',input('password','password'))
        ],'测试并保存',async p=>{
            try {info('WebDAV 连接已保存',await api('syncConfigure',{...p,provider}));}
            catch(error){info('WebDAV 连接失败',error.message);}
        },'下载前的本机备份目录：'+(config.backupFolder || '尚未设置，请在同步面板选择'));
    } else if(provider==='other'){
        try {
            const result=await api('syncConfigure',{provider,folder:config.folder});
            if(result)await syncPanel(provider);
        } catch(error){info('目录设置失败',error.message);}
    } else {
        if(!config.backupFolder){backupFolderPrompt();return;}
        const fields=[label('OAuth 客户端 ID',input('clientId','text',config.clientId))];
        if(provider==='google')fields.push(label('OAuth 客户端密钥',input('clientSecret','password')));
        modal(name+'登录',fields,'获取登录验证码',async p=>{
            try {await authorizeCloud(name,await api('syncAuthStart',{...p,provider}));}
            catch(error){info(name+'登录失败',error.message);}
        },'浏览器登录后会保存授权。下载前的本机备份目录：'+config.backupFolder);
    }
}
async function authorizeCloud(name,flow) {
    const open=()=>api('syncAuthOpen',flow.id);
    const d=syncDialog(name+'浏览器授权','在 '+flow.website+' 输入验证码 '+flow.code+' 并确认授权。',[
        button('打开登录网页',open,'primary'),button('取消',()=>$('#dialog').close())
    ]);
    const prompt=d.firstChild;
    const active=()=>d.open&&d.firstChild===prompt;
    let finished=false, wait=flow.interval;
    try {
        await open();
        while(active()){
            await new Promise(resolve=>setTimeout(resolve,wait));
            if(!active())break;
            const result=await api('syncAuthPoll',flow.id);
            if(result.authorized){
                finished=true;
                if(active())info(name+'已登录','云端授权已保存。');
                return;
            }
            wait=result.wait;
        }
    } catch(error){
        if(active())info(name+'登录失败',error.message);
    } finally {
        if(!finished)await api('syncAuthCancel',flow.id).catch(()=>{});
    }
}
function transferSync(provider,operation,config) {
    const upload=operation==='upload';
    const action=upload?'上传':'下载';
    if(!upload&&!config.backupFolder){backupFolderPrompt();return;}
    modal(syncNames[provider]+action,[label('同步加密密码（12 至 128 字符）',input('secret','password'))],
        '确认'+action,async ({secret})=>{
            try {
                await flush();
                const result=await api('syncTransfer',{provider,operation,secret});
                state=await api('data');render();
                info(action+'完成',result);
            } catch(error){info(action+'失败',error.message);}
        },upload?(provider==='other'?'在同步目录创建本机加密快照。':'将本机加密快照设为云端当前备份。'):
            '先在 '+config.backupFolder+' 保存本机加密备份，再合并云端记录。备份使用本次输入的密码。');
}

window.addEventListener('keydown',event=>{
    if(draft?.state!==0||$('#dialog').open||!state.markdownShortcuts)return;
    const key=markdownShortcuts.fromEvent(event);
    if(!key)return;
    const command=Object.keys(state.markdownShortcuts).find(id=>state.markdownShortcuts[id]===key);
    if(!markdownShortcuts.commands.has(command))return;
    event.preventDefault();
    event.stopImmediatePropagation();
    if(event.repeat)return;
    if(command==='help')run(help);
    else run(()=>insertExample(markdownShortcuts.examples.find(([id])=>id===command)[2]));
},true);
window.addEventListener('keydown',event=>{
    if(!state||$('#dialog').open)return;
    if(event.key==='Escape'&&focusMode){event.preventDefault();run(toggleFocus);}
    if(event.key==='F11'&&draft){event.preventDefault();run(toggleFocus);}
    if(event.ctrlKey&&event.key.toLowerCase()==='s'){event.preventDefault();run(flush);}
    if(!focusMode&&event.ctrlKey&&event.key.toLowerCase()==='n'){
        event.preventDefault();run(()=>page==='writing'?createWriting(book?'chapter':'book'):newDiary());
    }
});
window.journal.onClose?.(()=>run(async()=>{await flush();await api('exit');}));
login();

