const {app, BrowserWindow, dialog, globalShortcut, ipcMain, protocol, net, safeStorage, nativeImage} = require('electron');
const path = require('node:path');
const fs = require('node:fs');
const {pathToFileURL} = require('node:url');
const c = require('node:crypto');
const {Vault, sealBackup, readBackup, maxBackup, snapshot, mergeNotes, isBackup} = require('./vault.cjs');
const {commands, normalize} = require('./ui/shortcuts.js');

protocol.registerSchemesAsPrivileged([{scheme:'emoscroll', privileges:{
    standard:true, secure:true, supportFetchAPI:true, corsEnabled:true
}}]);
app.setName('心事卷轴');
app.setAppUserModelId('app.emoscroll.windows');
let win, vault;
const origin = 'emoscroll://desktop';
const ui = path.join(__dirname, 'ui');
const markdown = app.isPackaged || fs.existsSync(path.join(__dirname, 'markdown'))
    ? path.join(__dirname, 'markdown') : path.join(__dirname, '../app/src/main/assets/markdown');
function asset(request) {
    const url = new URL(request.url);
    if (url.host !== 'desktop' || request.method !== 'GET') return new Response(null, {status:404});
    const urlPath = decodeURIComponent(url.pathname);
    const isVendor = urlPath.startsWith('/markdown/');
    const root = isVendor ? markdown : ui;
    const local = path.resolve(root, '.' + (isVendor ? urlPath.slice(9) : urlPath));
    if (!local.startsWith(root + path.sep) || !fs.existsSync(local) || !fs.statSync(local).isFile())
        return new Response(null, {status:404});
    return net.fetch(pathToFileURL(local).href);
}
function openWindow() {
    win = new BrowserWindow({
        title:'心事卷轴', width:1360, height:860, minWidth:760, minHeight:550,
        backgroundColor:'#f6f3ec', autoHideMenuBar:true,
        webPreferences:{preload:path.join(__dirname,'preload.cjs'), sandbox:true,
            contextIsolation:true, nodeIntegration:false, spellcheck:false}
    });
    win.setContentProtection(true);
    win.webContents.setWindowOpenHandler(() => ({action:'deny'}));
    win.webContents.on('will-navigate', event => event.preventDefault());
    win.webContents.session.on('will-download', event => event.preventDefault());
    win.on('close', event => {
        if (win.webContents.isCrashed()) return;
        event.preventDefault();
        win.webContents.send('journal:close');
    });
    win.on('closed', () => {win = null;});
    win.loadURL(origin+'/index.html');
}
function read(file, limit) {
    if (fs.statSync(file).size > limit) throw Error('文件过大');
    return fs.readFileSync(file);
}
async function pick(filters) {
    const result = await dialog.showOpenDialog(win, {properties:['openFile'], filters});
    return result.canceled ? null : result.filePaths[0];
}
async function save(suggested, filters) {
    const result = await dialog.showSaveDialog(win, {defaultPath:suggested, filters});
    return result.canceled ? null : result.filePath;
}
function filename(value) {
    return String(value || '文稿').replace(/[<>:"/\\|?*\x00-\x1f]/g, '_').slice(0,100);
}
const syncProviders = {onedrive:'OneDrive', google:'Google 云盘', other:'其他同步目录'};
function syncPassword(secret) {
    if (typeof secret !== 'string' || secret.length < 12 || secret.length > 128)
        throw Error('同步加密密码需为 12 至 128 个字符');
}
function syncSpace() {
    const name = vault.require().account.name.toLowerCase();
    return c.createHash('sha256').update('emoscroll-webdav-v1:' + name).digest('base64url');
}
function contentHash(bytes) {
    return c.createHash('sha256').update(bytes).digest('hex');
}
async function folderSync(p) {
    const {data} = vault.require();
    if (!Object.hasOwn(syncProviders,p?.provider)) throw Error('同步方式无效');
    syncPassword(p.secret);
    const choice = await dialog.showOpenDialog(win, {title:'选择'+syncProviders[p.provider]+'的同步目录',
        defaultPath:data.syncFolders?.[p.provider],properties:['openDirectory']});
    if (choice.canceled) return null;
    const folder = choice.filePaths[0];
    const prefix = 'emoscroll-sync-' + syncSpace() + '-';
    const snapshotName = new RegExp('^'+prefix+'([a-f0-9]{64})\\.emov$');
    const remote = new Map();
    const files = fs.readdirSync(folder,{withFileTypes:true})
        .filter(entry=>entry.isFile() && snapshotName.test(entry.name));
    for (const entry of files) {
        const bytes = read(path.join(folder,entry.name),maxBackup+64);
        if (!isBackup(bytes) || contentHash(bytes)!==snapshotName.exec(entry.name)[1])
            throw Error('同步文件尚未下载完成或已损坏：'+entry.name);
        mergeNotes(remote,await readBackup(p.secret,bytes));
    }
    const combined = new Map(data.notes.map(note=>[note.id,note]));
    const count = mergeNotes(combined,remote.values());
    const notes = [...combined.values()];
    const shouldWrite = !snapshot(notes).equals(snapshot([...remote.values()]));
    if (shouldWrite) {
        const bytes = await sealBackup(p.secret,notes);
        const temporary = path.join(folder,'.emoscroll-'+c.randomUUID()+'.tmp');
        try {
            fs.writeFileSync(temporary,bytes,{flag:'wx'});
            fs.renameSync(temporary,path.join(folder,prefix+contentHash(bytes)+'.emov'));
        } finally { fs.rmSync(temporary,{force:true}); }
    }
    if (count || folder !== data.syncFolders?.[p.provider])
        vault.update({...data,notes,syncFolders:{...data.syncFolders,[p.provider]:folder}});
    return shouldWrite ? '已合并 '+count+' 条记录，快照已交给同步目录' : '已合并 '+count+' 条记录，无需创建新快照';
}
async function remoteSync(p) {
    const folder = new URL(p.url);
    if (folder.protocol !== 'https:' || folder.username || folder.password || folder.search || folder.hash)
        throw Error('请输入不含凭据、查询参数或锚点的 HTTPS 目录');
    if (!p.test) syncPassword(p.secret);
    const space = syncSpace();
    const endpoint = folder.href.replace(/\/+$/, '') + '/emoscroll-' + space + '.emov';
    const headers = p.user ? {Authorization:'Basic ' + Buffer.from(p.user + ':' + (p.password || '')).toString('base64')} : {};
    const request = (options = {}) => fetch(endpoint,{redirect:'error',signal:AbortSignal.timeout(20000), headers,...options});
    let count = 0;
    for (let attempt=0;attempt<3;attempt++) {
        const remote = await request();
        if (![200,404].includes(remote.status)) throw Error('WebDAV 返回 HTTP '+remote.status);
        if (p.test) { await remote.body?.cancel(); return remote.ok ? '已找到加密备份' : '连接成功，远端尚无备份'; }
        let same = false;
        const etag = remote.headers.get('etag');
        if (remote.ok) {
            const chunks = []; let total = 0;
            for await (const chunk of remote.body) {
                total += chunk.length;
                if (total > maxBackup + 64) throw Error('远端文件超过 32 MiB');
                chunks.push(chunk);
            }
            const bytes = Buffer.concat(chunks);
            if (!isBackup(bytes)) throw Error('远端文件不是加密备份');
            const notes = await readBackup(p.secret,bytes);
            count += vault.merge(notes);
            same = snapshot(vault.require().data.notes).equals(snapshot(notes));
        }
        if (!same) {
            if (remote.ok && !/^"[^"]*"$/.test(etag || '')) throw Error('服务器未提供强 ETag，远端备份未覆盖');
            const cipher = await sealBackup(p.secret,vault.require().data.notes);
            const uploaded = await request({method:'PUT',body:cipher,headers:{...headers,
                'Content-Type':'application/octet-stream', [remote.ok?'If-Match':'If-None-Match']:remote.ok?etag:'*'}});
            if (uploaded.status===412) continue;
            if (!uploaded.ok) throw Error('上传返回 HTTP '+uploaded.status);
        }
        return '同步完成，合并 '+count+' 条记录';
    }
    throw Error('远端备份持续更新，请稍后重试');
}
const actions = {
    login: p => vault.login(p.user,p.password),
    register: p => vault.register(p.user,p.password),
    signout: () => vault.close(),
    recover: p => vault.recover(p.email,p.recovery,p.next),
    bind: p => vault.bind(p.email,p.password),
    change: p => vault.change(p.email,p.password,p.next),
    data: () => ({...vault.require().data, account:vault.status()}),
    put: p => vault.put(p),
    markdownShortcut: p => {
        const data = vault.require().data;
        if (!commands.has(p?.command)) throw Error('快捷键命令无效');
        const accelerator = normalize(p.accelerator);
        const shortcuts = {...data.markdownShortcuts};
        if (accelerator) {
            const conflict = Object.keys(shortcuts).find(id=>id!==p.command && shortcuts[id]===accelerator);
            if (conflict) throw Error('该快捷键已用于「'+commands.get(conflict)+'」');
            // Probe Windows availability without holding the global hotkey during editing.
            if (!globalShortcut.register(accelerator,()=>{}))
                throw Error('Windows 无法注册该快捷键，可能已被系统或其他程序占用');
            globalShortcut.unregister(accelerator);
            shortcuts[p.command]=accelerator;
        } else delete shortcuts[p.command];
        vault.update({...data,markdownShortcuts:shortcuts});
        return shortcuts;
    },
    appearance: p => {
        const data = vault.require().data;
        if (!['system','serif','mono','custom'].includes(p.font) || !Number.isInteger(p.size) || p.size < 14 || p.size > 30)
            throw Error('排版设置无效');
        vault.update({...data,appearance:{...data.appearance,font:p.font,size:p.size}});
    },
    font: async () => {
        const data = vault.require().data;
        const file = await pick([{name:'字体',extensions:['ttf','otf','ttc']}]);
        if (!file) return null;
        const content = read(file,24*1024*1024);
        const header = content.subarray(0,4).toString('hex');
        if (!['00010000','4f54544f','74746366'].includes(header)) throw Error('字体格式不受支持');
        const appearance = {...data.appearance, font:'custom', label:path.basename(file),custom:content.toString('base64')};
        vault.update({...data,appearance});
        return appearance;
    },
    photo: async () => {
        vault.require();
        const file = await pick([{name:'图片',extensions:['jpg','jpeg','png','webp','bmp','gif']}]);
        if (!file) return null;
        let image = nativeImage.createFromBuffer(read(file,24*1024*1024));
        if (image.isEmpty()) throw Error('无法读取图片');
        const size = image.getSize();
        if (Math.max(size.width,size.height)>1400) image = image.resize(size.width>=size.height?{width:1400}:{height:1400});
        for (let quality=88;quality>=36;quality-=8) {
            const data = image.toJPEG(quality);
            if (data.length<=750000) return data.toString('base64');
        }
        throw Error('图片太大');
    },
    importText: async () => {
        vault.require();
        const file = await pick([{name:'Markdown 或文本',extensions:['md','markdown','txt']}]);
        if (!file) return null;
        const body = new TextDecoder('utf-8',{fatal:true}).decode(read(file,760000));
        if (body.length > 180000) throw Error('文稿超过单章长度上限');
        return {title:path.parse(file).name.slice(0,120),body};
    },
    exportText: async p => {
        vault.require();
        const file = await save(filename(p.title)+'.md',[{name:'Markdown',extensions:['md']}]);
        if (file) fs.writeFileSync(file,p.body,'utf8');
        return !!file;
    },
    exportBackup: async p => {
        const data = vault.require().data;
        if (typeof p.password!=='string'||p.password.length<12||p.password.length>128)
            throw Error('备份密码需为 12 至 128 个字符');
        const file = await save('心事卷轴-'+new Date().toISOString().slice(0,10)+'.emov',[{name:'心事卷轴加密备份',extensions:['emov']}]);
        if (file) fs.writeFileSync(file,await sealBackup(p.password,data.notes));
        return !!file;
    },
    importBackup: async p => {
        vault.require();
        const file = await pick([{name:'心事卷轴备份',extensions:['emov','json']}]);
        return file ? vault.merge(await readBackup(p.password,read(file,maxBackup+64))) : null;
    },
    dav: remoteSync,
    folderSync,
    fullscreen: p => {win.setFullScreen(!!p);},
    exit: () => {setImmediate(() => win?.destroy());},
};

let sequence = Promise.resolve();
ipcMain.handle('journal', (event, action, payload) => {
    if (event.sender !== win?.webContents || event.senderFrame?.url !== origin+'/index.html' ||
        !Object.hasOwn(actions,action)) return {error:'请求无效'};
    const operation = sequence.then(async () => {
        try { return {value:await actions[action](payload)}; }
        catch (error) { return {error:error.message || '操作失败'}; }
    });
    sequence = operation.catch(() => {});
    return operation;
});
if (!app.requestSingleInstanceLock()) app.quit();
else {
    app.on('second-instance',() => {if (win?.isMinimized()) win.restore(); win?.focus();});
    app.whenReady().then(() => {
        protocol.handle('emoscroll',asset);
        const session = require('electron').session.defaultSession;
        session.setPermissionRequestHandler((_web,_permission,answer)=>answer(false));
        session.setPermissionCheckHandler(()=>false);
        session.webRequest.onBeforeRequest({urls:['http://*/*','https://*/*','ws://*/*','wss://*/*']},
            (_details,callback) => callback({cancel:true}));
        vault = new Vault(path.join(app.getPath('userData'),'vaults'),safeStorage);
        openWindow();
    });
    app.on('window-all-closed',()=>{vault?.close();app.quit();});
}

