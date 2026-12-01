'use strict';

const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const {sealBackup, readBackup, maxBackup, mergeNotes, isBackup} = require('./vault.cjs');

const microsoft = 'https://login.microsoftonline.com/common/oauth2/v2.0';
const google = 'https://oauth2.googleapis.com';
const drive = 'https://www.googleapis.com/drive/v3';
const graph = 'https://graph.microsoft.com/v1.0/me/drive';
const accounts = {
    onedrive:{code:microsoft+'/devicecode', token:microsoft+'/token',
        scope:'https://graph.microsoft.com/Files.ReadWrite.AppFolder offline_access', hosts:['www.microsoft.com','microsoft.com','login.microsoftonline.com']},
    google:{code:google+'/device/code', token:google+'/token',
        scope:'https://www.googleapis.com/auth/drive.appdata', hosts:['www.google.com','google.com']}
};
const providers = ['dav','onedrive','google','other'];
const limit = maxBackup + 64;
const sameFolder = (a,b) => path.resolve(a).toLowerCase() === path.resolve(b).toLowerCase();
const sha = bytes => crypto.createHash('sha256').update(bytes);

function checkedPassword(secret) {
    if (typeof secret !== 'string' || secret.length < 12 || secret.length > 128)
        throw Error('同步加密密码需为 12 至 128 个字符');
}

function request(url, options = {}) {
    return fetch(url,{signal:AbortSignal.timeout(45000),redirect:'manual',...options});
}

async function bytes(response, maximum = limit) {
    const chunks = [];
    let size = 0;
    if (response.body) for await (const chunk of response.body) {
        size += chunk.length;
        if (size > maximum) throw Error('返回的文件过大');
        chunks.push(chunk);
    }
    return Buffer.concat(chunks);
}

async function json(response) {
    return JSON.parse(await bytes(response,1024*1024));
}

async function check(response, operation) {
    if (response.ok) return response;
    await response.body?.cancel();
    if (response.status === 401) throw Error('登录凭据无效或已过期，请重新连接');
    throw Error(operation+'返回 HTTP '+response.status);
}

async function oauth(url, values) {
    const response = await request(url,{method:'POST',body:new URLSearchParams(values)});
    return json(response);
}

async function notes(secret, content) {
    if (!isBackup(content)) throw Error('同步文件不是加密备份');
    return readBackup(secret,content);
}

function savePackage(folder, name, content) {
    const temporary = path.join(folder,'.emoscroll-'+crypto.randomUUID()+'.tmp');
    const destination = path.join(folder,name);
    try {
        fs.writeFileSync(temporary,content,{flag:'wx',flush:true});
        fs.renameSync(temporary,destination);
    } finally {
        fs.rmSync(temporary,{force:true});
    }
    return destination;
}

function dav(config, name) {
    const folder = new URL(config.url);
    if (folder.protocol !== 'https:' || folder.username || folder.password || folder.search || folder.hash)
        throw Error('请输入不含凭据、查询参数或锚点的 HTTPS 目录');
    const url = folder.href.replace(/\/+$/, '')+'/'+name;
    const headers = config.user ? {Authorization:'Basic '+Buffer.from(config.user+':'+config.password).toString('base64')} : {};
    return {
        async get() {
            const response = await request(url,{headers});
            if (response.status === 404) {await response.body?.cancel(); return null;}
            return {etag:response.headers.get('etag'),content:await bytes(await check(response,'WebDAV 下载'))};
        },
        async put(content, previous) {
            if (previous && !/^"[^"]*"$/.test(previous.etag || ''))
                throw Error('服务器未提供强 ETag，无法安全覆盖已有备份');
            const response = await request(url,{method:'PUT',body:content,headers:{...headers,
                'Content-Type':'application/octet-stream',
                [previous?'If-Match':'If-None-Match']:previous?previous.etag:'*'}});
            if (response.status === 412) {
                await response.body?.cancel();
                throw Error('远端备份已被其他设备更新，请重新操作');
            }
            await (await check(response,'WebDAV 上传')).body?.cancel();
        }
    };
}

async function oneDrive(token, name, upload) {
    const headers = {Authorization:'Bearer '+token};
    const root = await json(await check(await request(graph+'/special/approot',{headers}),'OneDrive 应用目录读取'));
    if (!root.id) throw Error('OneDrive 未返回应用目录');
    const url = graph+'/items/'+encodeURIComponent(root.id)+':/'+name+':/content';
    if (upload) {
        await (await check(await request(url,{method:'PUT',body:upload,
            headers:{...headers,'Content-Type':'application/octet-stream'}}),'OneDrive 上传')).body?.cancel();
        return;
    }
    const response = await request(url,{headers});
    if (response.status === 404) {await response.body?.cancel(); return null;}
    if (response.status !== 302) return bytes(await check(response,'OneDrive 下载'));
    const target = new URL(response.headers.get('location'));
    await response.body?.cancel();
    if (target.protocol !== 'https:' || target.username || target.password) throw Error('OneDrive 下载地址无效');
    return bytes(await check(await request(target),'OneDrive 下载'));
}

async function googleDrive(token, name, upload) {
    const headers = {Authorization:'Bearer '+token};
    if (upload) {
        const type = 'application/octet-stream';
        const init = await check(await request('https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id',{
            method:'POST',body:JSON.stringify({name,parents:['appDataFolder']}),
            headers:{...headers,'Content-Type':'application/json; charset=UTF-8',
                'X-Upload-Content-Type':type,'X-Upload-Content-Length':String(upload.length)}
        }),'Google 云盘上传初始化');
        const location = init.headers.get('location');
        await init.body?.cancel();
        if (!location) throw Error('Google 云盘未返回上传地址');
        const target = new URL(location);
        if (target.origin !== 'https://www.googleapis.com' || target.username || target.password)
            throw Error('Google 云盘上传地址无效');
        await (await check(await request(target,{method:'PUT',body:upload,
            headers:{...headers,'Content-Type':type}}),'Google 云盘上传')).body?.cancel();
        return;
    }
    const query = new URLSearchParams({spaces:'appDataFolder',q:"name = '"+name+"' and trashed = false",
        orderBy:'createdTime desc',pageSize:'1',fields:'nextPageToken,files(id)'});
    let file;
    do {
        const result = await json(await check(await request(drive+'/files?'+query,{headers}),'Google 云盘备份查询'));
        file = result.files?.[0];
        if (file || !result.nextPageToken) break;
        query.set('pageToken',result.nextPageToken);
    } while (true);
    return file ? bytes(await check(await request(drive+'/files/'+encodeURIComponent(file.id)+'?alt=media',{headers}),
        'Google 云盘下载')) : null;
}

function createSync({vault, window, dialog, shell}) {
    const pending = new WeakMap();
    const session = () => vault().require();
    const settings = () => session().data;
    function configure(provider, config) {
        const data = settings();
        vault().update({...data,syncConnections:{...data.syncConnections,[provider]:config}});
    }
    function connection(provider) {
        return settings().syncConnections?.[provider] ||
            (provider === 'other' && (settings().syncFolders?.other || settings().syncFolders?.onedrive ||
                settings().syncFolders?.google) ? {folder:settings().syncFolders.other ||
                    settings().syncFolders.onedrive || settings().syncFolders.google} : {});
    }
    function localBackupFolder() {
        const folder = settings().syncBackupFolder;
        if (!folder) throw Error('请先设置下载前的本机备份目录');
        return folder;
    }
    async function access(provider, config) {
        const values = {client_id:config.clientId,grant_type:'refresh_token',refresh_token:config.refreshToken};
        if (provider === 'google') values.client_secret = config.clientSecret;
        const token = await oauth(accounts[provider].token,values);
        if (!token.access_token) throw Error(token.error === 'invalid_grant' ? '云端授权已过期，请重新登录' :
            '无法刷新云端授权'+(token.error ? '（'+token.error+'）' : ''));
        if (token.refresh_token && token.refresh_token !== config.refreshToken)
            configure(provider,{...config,refreshToken:token.refresh_token});
        return token.access_token;
    }

    return {
        syncSettings: provider => {
            if (!providers.includes(provider)) throw Error('同步方式无效');
            const {url,user,folder,clientId,refreshToken} = connection(provider);
            return {url,user,folder,clientId,authorized:!!refreshToken,
                backupFolder:settings().syncBackupFolder,legacyFolders:settings().syncFolders};
        },
        syncPickBackup: async () => {
            const choice = await dialog.showOpenDialog(window(),{title:'选择下载前的本机备份目录',
                defaultPath:settings().syncBackupFolder,properties:['openDirectory','createDirectory']});
            if (choice.canceled) return null;
            const syncFolder = connection('other').folder;
            if (syncFolder && sameFolder(choice.filePaths[0],syncFolder)) throw Error('请选择与同步目录不同的本机备份目录');
            vault().update({...settings(),syncBackupFolder:choice.filePaths[0]});
            return choice.filePaths[0];
        },
        syncConfigure: async p => {
            if (p.provider === 'dav') {
                const old = connection('dav');
                const config = {url:p.url.trim(),user:p.user.trim(),password:p.password ||
                    (p.url.trim()===old.url && p.user.trim()===old.user ? old.password : '') || ''};
                const name = 'emoscroll-'+sha('emoscroll-webdav-v1:'+session().account.name.toLowerCase()).digest('base64url')+'.emov';
                const previous = await dav(config,name).get();
                configure('dav',config);
                return previous ? '连接成功，云端已有备份' : '连接成功，云端尚无备份';
            }
            if (p.provider !== 'other') throw Error('同步方式无效');
            const choice = await dialog.showOpenDialog(window(),{title:'选择其他同步目录',
                defaultPath:p.folder || connection('other').folder,properties:['openDirectory','createDirectory']});
            if (choice.canceled) return null;
            if (settings().syncBackupFolder && sameFolder(choice.filePaths[0],settings().syncBackupFolder))
                throw Error('请选择与本机备份不同的同步目录');
            configure('other',{folder:choice.filePaths[0]});
            return '同步目录已保存';
        },
        syncAuthStart: async ({provider,clientId,clientSecret}) => {
            if (!Object.hasOwn(accounts,provider)) throw Error('同步方式无效');
            localBackupFolder();
            const cloud = accounts[provider];
            clientId = clientId.trim();
            clientSecret = provider === 'google' ? clientSecret.trim() : '';
            if (!(provider === 'google' ? /^[\w.-]+\.apps\.googleusercontent\.com$/i : /^[0-9a-f-]{36}$/i).test(clientId) ||
                    (provider === 'google' && !clientSecret)) throw Error('请输入有效的 OAuth 客户端配置');
            const code = await oauth(cloud.code,{client_id:clientId,scope:cloud.scope});
            if (!code.device_code || !code.user_code) throw Error('无法开始云端授权'+(code.error ? '（'+code.error+'）' : ''));
            const verification = new URL(code.verification_uri || code.verification_url);
            if (verification.protocol !== 'https:' || !cloud.hosts.includes(verification.hostname) ||
                    verification.username || verification.password) throw Error('授权地址无效');
            const id = crypto.randomUUID();
            const interval = Math.max(5,Number(code.interval)||5)*1000;
            pending.set(session(),{id,provider,clientId,clientSecret,code:code.device_code,interval,
                next:Date.now()+interval,expires:Date.now()+Number(code.expires_in)*1000,link:verification.href});
            return {id,code:code.user_code,interval,website:verification.href};
        },
        syncAuthOpen: async id => {
            const flow = pending.get(session());
            if (flow?.id !== id) throw Error('请重新开始授权');
            await shell.openExternal(flow.link);
        },
        syncAuthPoll: async id => {
            const current = session();
            const flow = pending.get(current);
            if (flow?.id !== id) throw Error('请重新开始授权');
            if (Date.now() >= flow.expires) {pending.delete(current); throw Error('登录验证码已过期');}
            if (Date.now() < flow.next) return {wait:flow.next-Date.now()};
            const values = {client_id:flow.clientId,grant_type:'urn:ietf:params:oauth:grant-type:device_code',
                device_code:flow.code};
            if (flow.provider === 'google') values.client_secret = flow.clientSecret;
            const token = await oauth(accounts[flow.provider].token,values);
            if (token.error === 'slow_down') flow.interval += 5000;
            flow.next = Date.now()+flow.interval;
            if (['authorization_pending','slow_down'].includes(token.error)) return {wait:flow.interval};
            pending.delete(current);
            if (!token.access_token || !token.refresh_token) throw Error('云端授权失败'+(token.error ? '（'+token.error+'）' : ''));
            configure(flow.provider,{clientId:flow.clientId,clientSecret:flow.clientSecret,refreshToken:token.refresh_token});
            return {authorized:true};
        },
        syncAuthCancel: id => {
            if (pending.get(session())?.id === id) pending.delete(session());
        },
        syncDisconnect: provider => {
            if (!Object.hasOwn(accounts,provider)) throw Error('同步方式无效');
            configure(provider,{clientId:connection(provider).clientId});
        },
        syncTransfer: async ({provider,operation,secret}) => {
            if (!providers.includes(provider) || !['upload','download'].includes(operation)) throw Error('同步操作无效');
            checkedPassword(secret);
            const config = connection(provider);
            if (provider === 'dav' && !config.url) throw Error('请先保存 WebDAV 连接');
            if (provider === 'other' && !config.folder) throw Error('请先选择同步目录');
            if (Object.hasOwn(accounts,provider) && !config.refreshToken) throw Error('请先登录云盘');
            const {account,data} = session();
            const space = sha('emoscroll-webdav-v1:'+account.name.toLowerCase()).digest('base64url');
            const name = 'emoscroll-'+space+'.emov';
            const upload = operation === 'upload';
            let backup;
            try {
                if (!upload) {
                    const folder = localBackupFolder();
                    if (provider === 'other' && sameFolder(fs.realpathSync(folder),fs.realpathSync(config.folder)))
                        throw Error('本机备份目录与同步目录相同，请重新设置');
                    const content = await sealBackup(secret,data.notes);
                    backup = savePackage(folder,'心事卷轴-下载前-'+new Date().toISOString().replace(/[:.]/g,'-')+
                        '-'+crypto.randomUUID()+'.emov',content);
                }
                const content = upload ? await sealBackup(secret,data.notes) : null;
                let remote;
                if (provider === 'dav') {
                    const client = dav(config,name);
                    const previous = await client.get();
                    if (upload) {
                        if (previous) await notes(secret,previous.content);
                        await client.put(content,previous);
                    } else remote = previous?.content;
                } else if (provider === 'other') {
                    const prefix = 'emoscroll-sync-'+space+'-';
                    if (upload) {
                        savePackage(config.folder,prefix+sha(content).digest('hex')+'.emov',content);
                    } else {
                        const pattern = new RegExp('^'+prefix+'([a-f0-9]{64})\\.emov$');
                        const combined = new Map();
                        let found = false;
                        for (const entry of fs.readdirSync(config.folder,{withFileTypes:true})) {
                            const match = pattern.exec(entry.name);
                            if (!entry.isFile() || !match) continue;
                            const file = path.join(config.folder,entry.name);
                            if (fs.statSync(file).size > limit) throw Error('同步文件过大');
                            const buffer = fs.readFileSync(file);
                            if (sha(buffer).digest('hex') !== match[1]) throw Error('同步文件尚未下载完成或已损坏');
                            mergeNotes(combined,await notes(secret,buffer));
                            found = true;
                        }
                        if (!found) throw Error('同步目录没有可下载的备份');
                        return '已合并 '+vault().merge(combined.values())+' 条记录。\n下载前备份已保存至 '+backup;
                    }
                } else {
                    const transfer = provider === 'onedrive' ? oneDrive : googleDrive;
                    remote = await transfer(await access(provider,config),name,content);
                }
                if (upload) return provider === 'other' ? '加密快照已保存到同步目录' : '本机加密快照已上传';
                if (!remote) throw Error('云端尚无可下载的备份');
                return '已合并 '+vault().merge(await notes(secret,remote))+' 条记录。\n下载前备份已保存至 '+backup;
            } catch (error) {
                if (!upload) throw Error(error.message+(backup ? '\n下载前备份已保存至 '+backup :
                    '\n本机备份未完成，已停止下载。'));
                throw error;
            }
        }
    };
}

module.exports = {createSync};
