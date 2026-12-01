const fs = require('node:fs');
const path = require('node:path');
const c = require('node:crypto');
const { promisify } = require('node:util');
const derive = promisify(c.pbkdf2);
const magic = Buffer.from([69, 77, 79, 86, 1]);
const backupLabel = 'emoscroll-encrypted-backup-v1';
const maxBackup = 32 * 1024 * 1024;
const idFormat = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const moods = ['', '喜', '怒', '忧', '思', '悲', '恐', '惊'];

function encrypt(key, label, plain) {
    const nonce = c.randomBytes(12);
    const cipher = c.createCipheriv('aes-256-gcm', key, nonce);
    cipher.setAAD(Buffer.from(label));
    return Buffer.concat([nonce, cipher.update(plain), cipher.final(), cipher.getAuthTag()]);
}

function decrypt(key, label, bytes) {
    if (bytes.length < 28) throw Error('密文不完整');
    const decipher = c.createDecipheriv('aes-256-gcm', key, bytes.subarray(0, 12));
    decipher.setAAD(Buffer.from(label));
    decipher.setAuthTag(bytes.subarray(-16));
    return Buffer.concat([decipher.update(bytes.subarray(12, -16)), decipher.final()]);
}

function atomic(file, data) {
    const temp = file + '.' + c.randomUUID() + '.tmp';
    try {
        fs.writeFileSync(temp, data, {flag: 'wx', flush: true});
        const pause = new Int32Array(new SharedArrayBuffer(4));
        for (let attempt = 0;; attempt++) {
            try {
                fs.renameSync(temp, file);
                break;
            } catch (error) {
                if (process.platform !== 'win32' || !['EPERM', 'EACCES', 'EBUSY'].includes(error.code) ||
                    attempt === 12) throw error;
                Atomics.wait(pause, 0, 0, 25 + attempt * 10);
            }
        }
    } finally { if (fs.existsSync(temp)) fs.unlinkSync(temp); }
}

function password(value, minimum = 8) {
    if (typeof value !== 'string' || value.length < minimum || value.length > 256)
        throw Error('密码须为 ' + minimum + ' 至 256 个字符');
    return value;
}

function address(value) {
    const email = String(value || '').trim().toLowerCase();
    if (email.length > 254 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) throw Error('请输入有效的邮箱地址');
    return email;
}

async function withKey(secret, salt, androidBackup, apply) {
    const key = await derive(secret, salt, androidBackup ? 1300000 : 600000, 32, androidBackup ? 'sha1' : 'sha256');
    try { return apply(key); }
    finally { key.fill(0); }
}

async function wrap(secret, label, key) {
    const salt = c.randomBytes(16);
    const bytes = await withKey(secret, salt, false, derived => encrypt(derived, label, key));
    return Buffer.concat([salt, bytes]).toString('base64');
}

async function unwrap(secret, label, encoded, error) {
    if (typeof secret !== 'string' || secret.length > 256) throw Error(error);
    const data = Buffer.from(encoded || '', 'base64');
    try { return await withKey(secret, data.subarray(0, 16), false, key => decrypt(key, label, data.subarray(16))); }
    catch { throw Error(error); }
}

function text(value, limit) {
    if (typeof value !== 'string' || value.length > limit) throw Error('正文或字段超过长度限制');
    return value;
}

function note(value, version = 2) {
    const {id, created, updated, state} = value;
    const kind = version === 1 ? 'note' : value.kind || 'note';
    const parent = version === 1 ? '' : value.parent || '';
    const position = version === 1 ? 0 : value.position ?? 0;
    if (!idFormat.test(id) || !Number.isSafeInteger(created) || created <= 0 ||
        !Number.isSafeInteger(updated) || updated < created || updated > 253402300799999 ||
        ![0, 1, 2].includes(state) || !['note', 'book', 'chapter'].includes(kind) ||
        (kind === 'chapter' ? !idFormat.test(parent) || !Number.isInteger(position) || position < 1 || position > 1e6
            : parent !== '' || position !== 0)) throw Error('记录字段无效');
    const title = text(value.title, 120);
    const body = text(value.body, kind === 'chapter' ? 180000 : 24000);
    const song = text(value.song, 240);
    const mood = value.mood;
    const photo = value.photo ?? null;
    if (!moods.includes(mood) ||
        (photo !== null && (typeof photo !== 'string' || photo.length > 1e6 ||
         !/^[A-Za-z0-9+/]*={0,2}$/.test(photo) || Buffer.from(photo, 'base64').length > 750000)) ||
        (kind !== 'note' && (photo || song || mood)) || (state === 2 && (title || body || song || mood || photo)))
        throw Error('记录内容无效');
    return {id, created, updated, state, kind, parent, position, title, body, song, mood, photo};
}

function snapshot(notes) {
    if (notes.length > 50000) throw Error('备份记录过多');
    const rows = notes.map(value => note(value)).sort((a, b) => a.id.localeCompare(b.id));
    const body = Buffer.from(JSON.stringify({format: 'emoscroll-rebuilt',
        version: rows.some(n => n.kind !== 'note') ? 2 : 1, notes: rows}));
    if (body.length > maxBackup) throw Error('备份文件超过 32 MiB');
    return body;
}

function compareNotes(a, b) {
    for (const field of ['updated','state','created','kind','parent','position','title','body','mood','song','photo']) {
        const first = a[field] ?? '';
        const second = b[field] ?? '';
        if (first !== second) return first > second ? 1 : -1;
    }
    return 0;
}

function mergeNotes(target, rows) {
    let count = 0;
    for (const row of rows) {
        const previous = target.get(row.id);
        if (!previous || compareNotes(row, previous) > 0) {
            target.set(row.id, row);
            count++;
        }
    }
    return count;
}

function parse(body) {
    if (body.length > maxBackup) throw Error('备份文件超过 32 MiB');
    const data = JSON.parse(body.toString('utf8').replace(/^\uFEFF/, ''));
    if (data.format !== 'emoscroll-rebuilt' || ![1, 2].includes(data.version) ||
        !Array.isArray(data.notes) || data.notes.length > 50000) throw Error('备份格式不受支持');
    const notes = data.notes.map(value => note(value, data.version));
    if (new Set(notes.map(value => value.id)).size !== notes.length) throw Error('备份包含重复记录');
    return notes;
}

async function sealBackup(secret, notes) {
    const salt = c.randomBytes(16);
    const body = snapshot(notes);
    try {
        const packed = await withKey(password(secret, 8), salt, true, key => encrypt(key, backupLabel, body));
        return Buffer.concat([magic, salt, packed]);
    } finally { body.fill(0); }
}

async function readBackup(secret, bytes) {
    if (!bytes.subarray(0, 5).equals(magic)) return parse(bytes);
    let plain;
    try { plain = await withKey(password(secret, 8), bytes.subarray(5, 21), true,
        key => decrypt(key, backupLabel, bytes.subarray(21))); }
    catch { throw Error('备份密码错误或文件已损坏'); }
    try { return parse(plain); } finally { plain.fill(0); }
}

class Vault {
    constructor(directory, safeStorage) {
        fs.mkdirSync(directory, {recursive: true});
        this.directory = directory;
        this.registry = path.join(directory, 'accounts.json');
        this.safeStorage = safeStorage;
    }
    accounts() { return fs.existsSync(this.registry) ? JSON.parse(fs.readFileSync(this.registry, 'utf8')) : []; }
    saveAccounts(accounts) { atomic(this.registry, JSON.stringify(accounts)); }
    emailToken(email) {
        const file = path.join(this.directory, 'device.key');
        if (!this.safeStorage.isEncryptionAvailable()) throw Error('Windows 凭据保护暂不可用');
        if (!fs.existsSync(file)) atomic(file, this.safeStorage.encryptString(c.randomBytes(32).toString('hex')));
        const secret = Buffer.from(this.safeStorage.decryptString(fs.readFileSync(file)), 'hex');
        try { return c.createHmac('sha256', secret).update(address(email)).digest('hex'); }
        finally { secret.fill(0); }
    }
    account(accounts, user) {
        const name = String(user || '').trim().toLowerCase();
        return name.includes('@') ? accounts.find(row => row.email === this.emailToken(name)) :
            accounts.find(row => row.name.toLowerCase() === name);
    }
    file(account) { return path.join(this.directory, account.id + '.vault'); }
    label(account) { return 'windows-journal:' + account.id; }
    require() { if (!this.session) throw Error('请先登录'); return this.session; }
    status() { return this.session ? {name: this.session.account.name, bound: !!this.session.account.email} : null; }
    async register(user, secret) {
        if (this.session) throw Error('请先退出当前账号');
        const name = String(user || '').trim();
        if (!/^[\p{L}\p{N}_-]{2,40}$/u.test(name)) throw Error('用户名须为 2 至 40 个字母、汉字、数字、下划线或连字符');
        const accounts = this.accounts();
        if (this.account(accounts, name)) throw Error('此用户名已存在');
        const key = c.randomBytes(32);
        const account = {name, id: c.randomUUID()};
        try {
            account.password = await wrap(password(secret), account.id, key);
            this.saveVault(account, key, {notes: [], appearance: {font: 'system', size: 18}});
            this.saveAccounts([...accounts, account]);
        } finally { key.fill(0); }
        return this.login(name, secret);
    }
    async login(user, secret) {
        if (this.session) throw Error('请先退出当前账号');
        const account = this.account(this.accounts(), user);
        if (!account) throw Error('账号或密码错误');
        const key = await unwrap(secret, account.id, account.password, '账号或密码错误');
        try {
            const plain = decrypt(key, this.label(account), fs.readFileSync(this.file(account)));
            try { this.session = {account, key, data: JSON.parse(plain.toString('utf8'))}; }
            finally { plain.fill(0); }
        } catch (error) { key.fill(0); throw error; }
        return this.status();
    }
    close() { if (this.session) this.session.key.fill(0); this.session = null; }
    saveVault(account, key, data) {
        const plain = Buffer.from(JSON.stringify(data));
        try { atomic(this.file(account), encrypt(key, this.label(account), plain)); }
        finally { plain.fill(0); }
    }
    update(data) {
        const session = this.require();
        this.saveVault(session.account, session.key, data);
        session.data = data;
    }
    async bind(email, secret) {
        const session = this.require(), accounts = this.accounts();
        const check = await unwrap(secret, session.account.id, session.account.password, '当前密码不正确');
        check.fill(0);
        const digest = this.emailToken(email);
        if (accounts.some(row => row.id !== session.account.id && row.email === digest)) throw Error('邮箱已被其他账号绑定');
        const recovery = c.randomBytes(24).toString('base64url');
        const changed = {...session.account, email: digest,
            recovery: await wrap(recovery, session.account.id + ':recovery', session.key)};
        this.saveAccounts(accounts.map(row => row.id === changed.id ? changed : row));
        session.account = changed;
        return recovery;
    }
    async change(email, old, next) {
        const session = this.require(), account = session.account;
        if (!account.email) throw Error('修改密码前请绑定恢复邮箱');
        if (this.emailToken(email) !== account.email) throw Error('绑定邮箱不正确');
        const key = await unwrap(old, account.id, account.password, '当前密码不正确');
        try { await this.replacePassword(account, key, next); }
        finally { key.fill(0); }
    }
    async recover(email, recovery, next) {
        if (this.session) throw Error('请先退出当前账号');
        const account = this.accounts().find(row => row.email === this.emailToken(email));
        if (!account) throw Error('邮箱或恢复密钥不正确');
        const key = await unwrap(String(recovery || '').trim(), account.id + ':recovery', account.recovery,
            '邮箱或恢复密钥不正确');
        try { await this.replacePassword(account, key, next); }
        finally { key.fill(0); }
    }
    async replacePassword(account, key, next) {
        const updated = {...account, password: await wrap(password(next), account.id, key)};
        this.saveAccounts(this.accounts().map(row => row.id === updated.id ? updated : row));
        if (this.session?.account.id === updated.id) this.session.account = updated;
    }
    put(rows) {
        const data = this.require().data;
        const notes = new Map(data.notes.map(value => [value.id, value]));
        const saved = rows.map(value => {
            const previous = notes.get(value.id);
            const timestamp = Math.max(Date.now(), previous ? previous.updated + 1 : 0);
            const next = note({...value, created: previous?.created || timestamp, updated: timestamp});
            notes.set(next.id, next);
            return next;
        });
        this.update({...data, notes: [...notes.values()]});
        return saved;
    }
    merge(rows) {
        const data = this.require().data;
        const notes = new Map(data.notes.map(value => [value.id, value]));
        const count = mergeNotes(notes, rows);
        if (count) this.update({...data, notes: [...notes.values()]});
        return count;
    }
}

module.exports = {Vault, sealBackup, readBackup, maxBackup, snapshot, mergeNotes, isBackup: bytes => bytes.subarray(0, 5).equals(magic)};

