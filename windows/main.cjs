const {app, BrowserWindow, dialog, globalShortcut, ipcMain, protocol, net, safeStorage, nativeImage} = require('electron');
const path = require('node:path');
const {randomUUID} = require('node:crypto');
const fs = require('node:fs');
const {pathToFileURL} = require('node:url');

const {Vault, sealBackup, readBackup, maxBackup} = require('./vault.cjs');
const {createSync} = require('./sync.cjs');
const {collectWriting, formats, pdfHtml, labelPdfChapters, writingBytes} = require('./writing-export.cjs');
const {commands, normalize} = require('./ui/shortcuts.js');

protocol.registerSchemesAsPrivileged([{scheme:'emoscroll', privileges:{
    standard:true, secure:true, supportFetchAPI:true, corsEnabled:true
}}]);
app.setName('心事卷轴');
app.setAppUserModelId('app.emoscroll.windows');
let win, vault;
const origin = 'emoscroll://desktop';
const ui = path.join(__dirname, 'ui');
const printPages = new Map();
const markdown = app.isPackaged || fs.existsSync(path.join(__dirname, 'markdown'))
    ? path.join(__dirname, 'markdown') : path.join(__dirname, '../app/src/main/assets/markdown');
function asset(request) {
    const url = new URL(request.url);
    if (url.host !== 'desktop' || request.method !== 'GET') return new Response(null, {status:404});
    const urlPath = decodeURIComponent(url.pathname);
    if (urlPath.startsWith('/_print/')) {
        const page = printPages.get(urlPath);
        return page === undefined ? new Response(null,{status:404}) : new Response(page,{
            headers:{'Content-Type':'text/html; charset=utf-8','Cache-Control':'no-store'}
        });
    }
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
async function printWriting(book) {
    const route = '/_print/'+randomUUID();
    const print = new BrowserWindow({show:false,webPreferences:{
        sandbox:true,contextIsolation:true,nodeIntegration:false,javascript:false
    }});
    print.setContentProtection(true);
    try {
        printPages.set(route,pdfHtml(book));
        await print.loadURL(origin+route);
        const pdf = await print.webContents.printToPDF({preferCSSPageSize:true,generateTaggedPDF:true,generateDocumentOutline:true});
        return await labelPdfChapters(pdf,book.chapters);
    } finally {
        printPages.delete(route);
        if (!print.isDestroyed()) print.destroy();
    }
}
async function exportWriting({id,format}) {
    if (!Object.hasOwn(formats,format)) throw Error('不支持的文稿格式');
    const book = collectWriting(vault.require().data.notes,id);
    const suffix = '.'+format;
    const file = await save(filename(book.title)+suffix,[{name:formats[format],extensions:[format]}]);
    if (!file) return false;
    if (!file.toLowerCase().endsWith(suffix)) throw Error('请使用 '+suffix+' 扩展名');
    const content = format==='pdf' ? await printWriting(book) : writingBytes(book,format);
    const temporary = path.join(path.dirname(file),'.emoscroll-export-'+randomUUID()+'.tmp');
    try {
        fs.writeFileSync(temporary,content,{flag:'wx'});
        fs.renameSync(temporary,file);
    } catch (error) {
        if (['EACCES','EPERM','EBUSY'].includes(error.code)) throw Error('无法写入文稿，请关闭打开该文件的程序或更换保存位置');
        throw error;
    } finally { fs.rmSync(temporary,{force:true}); }
    return true;
}
const sync = createSync({vault:()=>vault, window:()=>win, dialog, shell:require('electron').shell});
const actions = {
    login: p => vault.login(p.user,p.password),
    register: p => vault.register(p.user,p.password),
    signout: () => vault.close(),
    recover: p => vault.recover(p.email,p.recovery,p.next),
    bind: p => vault.bind(p.email,p.password),
    change: p => vault.change(p.email,p.password,p.next),
    data: () => {
        const {syncConnections, ...data} = vault.require().data;
        return {...data, account:vault.status()};
    },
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
    exportWriting,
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
    ...sync,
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

