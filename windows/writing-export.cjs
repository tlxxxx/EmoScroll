'use strict';

const {randomUUID} = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
function vendor(name) {
    const bundled = path.join(__dirname, 'writing-vendor', name + '.cjs');
    return require(fs.existsSync(bundled) ? bundled : name);
}
const markdown = vendor('markdown-it')({html:false, breaks:true, xhtmlOut:true, maxNesting:60});
const {zipSync, strToU8} = vendor('fflate');
const {PDFDocument, PDFDict, PDFName, PDFHexString} = vendor('pdf-lib');
const assets = fs.existsSync(path.join(__dirname,'writing')) ? path.join(__dirname,'writing')
    : path.join(__dirname,'../app/src/main/assets/writing');
const asset = name => fs.readFileSync(path.join(assets,name),'utf8');
const formats = {txt:'TXT 纯文本',md:'Markdown 文本',epub:'EPUB 电子书',pdf:'PDF 文档',docx:'Word 文档'};
const xml = '<?xml version="1.0" encoding="UTF-8"?>\n';
const wordNs = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main';
const relNs = 'http://schemas.openxmlformats.org/package/2006/relationships';
const officeRel = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships';
const clean = value => value.replace(/[^\t\n\r\u0020-\uD7FF\uE000-\uFFFD\u{10000}-\u{10FFFF}]/gu,'');
const escape = value => clean(value).replace(/[&<>"']/g,ch=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&apos;'})[ch]);
const title = (value,fallback) => clean(value).replace(/\s+/g,' ').trim() || fallback;
const chapterNumber = /^第[ \t]*[0-9０-９零〇一二三四五六七八九十百千万两]+[ \t]*[章节回卷集部篇]/u;

markdown.renderer.rules.image = (tokens,i) => '<span>图片：'+escape(tokens[i].content)+'</span>';
markdown.renderer.rules.link_open = () => '<span>';
markdown.renderer.rules.link_close = () => '</span>';
markdown.renderer.rules.heading_open = (tokens,i,options,env) => env.print ? '<p class="subheading">'
    : '<h'+Math.min(6,Number(tokens[i].tag[1])+1)+'>';
markdown.renderer.rules.heading_close = (tokens,i,options,env) => env.print ? '</p>\n'
    : '</h'+Math.min(6,Number(tokens[i].tag[1])+1)+'>\n';

function inlineRuns(children) {
    const runs = [], marks = [];
    for (const child of children) {
        const [mark,event] = child.type.split('_');
        if (['strong','em','s'].includes(mark)) {
            if (event === 'open') marks.push(mark);
            else marks.pop();
            continue;
        }
        let text = child.content;
        if (child.type === 'image') text = '图片：'+text;
        if (child.type === 'softbreak' || child.type === 'hardbreak') text = '\n';
        if (text) runs.push({text,marks:[...marks],code:child.type==='code_inline'});
    }
    return runs;
}

function blocks(body) {
    const result = [], lists = [];
    let marker = '', quote = 0, heading = false, row = null, cells = 0;
    for (const token of markdown.parse(body,{})) {
        switch (token.type) {
        case 'heading_open': heading = true; break;
        case 'heading_close': heading = false; break;
        case 'blockquote_open': quote++; break;
        case 'blockquote_close': quote--; break;
        case 'ordered_list_open': lists.push(Number(token.attrGet('start') || 1)); break;
        case 'bullet_list_open': lists.push(null); break;
        case 'ordered_list_close':
        case 'bullet_list_close': lists.pop(); break;
        case 'list_item_open': {
            const last = lists.length-1;
            marker = '  '.repeat(last)+(lists[last]===null?'• ':lists[last]++ + '. ');
            break;
        }
        case 'list_item_close': marker = ''; break;
        case 'tr_open': row = []; cells = 0; break;
        case 'tr_close': result.push({style:'Normal',runs:row}); row = null; break;
        case 'fence':
        case 'code_block': result.push({style:'Code',runs:[{text:token.content.replace(/\n$/,'')}]}); break;
        case 'hr': result.push({style:'Normal',runs:[{text:'⁂'}]}); break;
        case 'inline': {
            const runs = inlineRuns(token.children);
            if (row !== null) {
                if (cells++) row.push({text:'\t'});
                row.push(...runs);
            } else {
                if (marker) { runs.unshift({text:marker}); marker = ''; }
                result.push({style:heading?'Heading2':quote?'Quote':'Normal',runs});
            }
            break;
        }
        }
    }
    return result;
}

function demoteHeadings(body) {
    const source = body.replace(/\r\n?/g,'\n').split('\n');
    for (const token of markdown.parse(body,{}).reverse()) {
        if (token.level !== 0 || !token.map) continue;
        const [start,end] = token.map;
        if (token.type === 'heading_open') {
            const level = '#'.repeat(Math.min(6,Number(token.tag[1])+2));
            if (token.markup.startsWith('#')) {
                source[start] = source[start].replace(/^ {0,3}#{1,6}(?=[ \t]|$)/,level);
            } else {
                source.splice(start,end-start,level+' '+source.slice(start,end-1).map(line=>line.trim()).join(' '));
            }
        } else if (token.type === 'fence' && end >= source.length-1) {
            const closing = new RegExp('^ {0,3}'+token.markup[0]+'{'+token.markup.length+',}[ \\t]*$');
            if (end===start+1 || !closing.test(source[end-1])) source.splice(end,0,token.markup);
        }
    }
    return source.join('\n');
}

function bookText(book, format) {
    const markdownTitle = text => text.replace(/([\\*_{}\[\]()<>#!&~|])/g,'\\$1')
        .replaceAll(String.fromCharCode(96),'\\'+String.fromCharCode(96));
    if (format === 'txt') {
        const content = book.chapters.map((chapter,i)=>{
            const label = book.whole && !chapterNumber.test(chapter.title) ? '第'+(i+1)+'章 '+chapter.title : chapter.title;
            const body = blocks(chapter.body).map(block=>block.runs.map(run=>run.text).join('')).join('\n\n');
            return label+'\n\n'+body;
        });
        return (book.whole?book.title+'\n\n':'')+content.join('\n\n')+'\n';
    }
    const chapters = book.chapters.map(chapter=>(book.whole?'## ':'# ')+markdownTitle(chapter.title)+'\n\n'+
        (book.whole?demoteHeadings(chapter.body):chapter.body));
    return (book.whole?'# '+markdownTitle(book.title)+'\n\n':'')+chapters.join('\n\n')+'\n';
}

function epub(book) {
    const id = 'urn:uuid:'+randomUUID(), name = escape(book.title);
    const files = {mimetype:[strToU8('application/epub+zip'),{level:0}]};
    const add = (file,value) => { files[file] = strToU8(value); };
    add('META-INF/container.xml',xml+'<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">'+
        '<rootfiles><rootfile full-path="EPUB/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>');
    add('EPUB/book.css',asset('book.css'));
    const manifest = [], order = [], nav = [], ncx = [];
    function page(heading, content) {
        return xml+'<!DOCTYPE html>\n<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"'+
            ' xml:lang="zh-CN" lang="zh-CN"><head><title>'+heading+'</title><link rel="stylesheet" type="text/css" href="book.css"/>'+
            '</head><body>'+content+'</body></html>';
    }
    book.chapters.forEach((chapter,i)=>{
        const key = 'chapter-'+(i+1), file = key+'.xhtml', label = escape(chapter.title);
        manifest.push('<item id="'+key+'" href="'+file+'" media-type="application/xhtml+xml"/>');
        order.push('<itemref idref="'+key+'"/>');
        nav.push('<li><a href="'+file+'">'+label+'</a></li>');
        ncx.push('<navPoint id="'+key+'" playOrder="'+(i+1)+'"><navLabel><text>'+label+
            '</text></navLabel><content src="'+file+'"/></navPoint>');
        add('EPUB/'+file,page(label,'<section epub:type="chapter"><h1>'+label+'</h1>'+clean(markdown.render(chapter.body))+'</section>'));
    });
    add('EPUB/nav.xhtml',page(name,'<h1>'+name+'</h1><nav epub:type="toc" id="toc"><h2>目录</h2><ol>'+nav.join('')+'</ol></nav>'));
    add('EPUB/toc.ncx',xml+'<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><head>'+
        '<meta name="dtb:uid" content="'+id+'"/><meta name="dtb:depth" content="1"/><meta name="dtb:totalPageCount" content="0"/>'+
        '<meta name="dtb:maxPageNumber" content="0"/></head><docTitle><text>'+name+'</text></docTitle><navMap>'+
        ncx.join('')+'</navMap></ncx>');
    add('EPUB/book.opf',xml+'<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="pub-id">'+
        '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="pub-id">'+id+'</dc:identifier><dc:title>'+name+
        '</dc:title><dc:language>zh-CN</dc:language><meta property="dcterms:modified">'+new Date().toISOString().replace(/\.\d+Z$/,'Z')+
        '</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'+
        '<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="css" href="book.css" media-type="text/css"/>'+
        manifest.join('')+'</manifest><spine toc="ncx"><itemref idref="nav"/>'+order.join('')+'</spine></package>');
    return zipSync(files);
}

function wordParagraph(style,runs,pageBreak = false) {
    const content = runs.map(({text,marks=[],code})=>{
        const properties = (code?'<w:rFonts w:ascii="Consolas" w:hAnsi="Consolas"/>':'')+
            (marks.includes('strong')?'<w:b/>':'')+(marks.includes('em')?'<w:i/>':'')+(marks.includes('s')?'<w:strike/>':'');
        const value = text.split(/(\r\n?|\n|\t)/).map(part=>part==='\t'?'<w:tab/>':/^[\r\n]/.test(part)?'<w:br/>':
            part?'<w:t xml:space="preserve">'+escape(part)+'</w:t>':'').join('');
        return '<w:r>'+(properties?'<w:rPr>'+properties+'</w:rPr>':'')+value+'</w:r>';
    }).join('');
    return '<w:p><w:pPr><w:pStyle w:val="'+style+'"/>'+(pageBreak?'<w:pageBreakBefore/>':'')+'</w:pPr>'+content+'</w:p>';
}

function docx(book) {
    const files = {};
    const add = (file,value) => { files[file] = strToU8(value); };
    add('[Content_Types].xml',xml+'<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'+
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'+
        '<Default Extension="xml" ContentType="application/xml"/>'+
        '<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'+
        '<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>');
    const relationship = (type,target) => xml+'<Relationships xmlns="'+relNs+'"><Relationship Id="rId1" Type="'+officeRel+
        '/'+type+'" Target="'+target+'"/></Relationships>';
    add('_rels/.rels',relationship('officeDocument','word/document.xml'));
    add('word/_rels/document.xml.rels',relationship('styles','styles.xml'));
    add('word/styles.xml',asset('word-styles.xml'));
    const paragraphs = book.whole?[wordParagraph('Title',[{text:book.title}])]:[];
    book.chapters.forEach((chapter,i)=>{
        paragraphs.push(wordParagraph('Heading1',[{text:chapter.title}],i>0));
        for (const block of blocks(chapter.body)) paragraphs.push(wordParagraph(block.style,block.runs));
    });
    add('word/document.xml',xml+'<w:document xmlns:w="'+wordNs+'"><w:body>'+paragraphs.join('')+
        '<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1260" w:bottom="1260" w:left="1440" w:right="1440"'+
        ' w:header="540" w:footer="540" w:gutter="0"/></w:sectPr></w:body></w:document>');
    return zipSync(files);
}

function pdfHtml(book) {
    const style = asset('book.css')+
        '@page{size:A4;margin:18mm 20mm}body{font:12pt/1.65 "Microsoft YaHei","Segoe UI",sans-serif;color:#1b1b1b}'+
        'section+section{break-before:page}.book-title{font-size:26pt;font-weight:bold;margin:0 0 14pt}'+
        'h1{font-size:20pt;margin:0 0 12pt}.subheading{font-size:14pt;font-weight:bold;margin-top:10pt;break-after:avoid}';
    return '<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" '+
        'content="default-src \'none\'; style-src \'unsafe-inline\'"><title>'+escape(book.title)+'</title><style>'+style+'</style></head><body>'+
        (book.whole?'<p class="book-title">'+escape(book.title)+'</p>':'')+
        book.chapters.map(chapter=>'<section><h1>'+escape(chapter.title)+'</h1>'+clean(markdown.render(chapter.body,{print:true}))+
        '</section>').join('')+'</body></html>';
}

function collectWriting(notes, id) {
    const item = notes.find(note=>note.id===id && note.state===0);
    if (!item || !['book','chapter'].includes(item.kind)) throw Error('找不到要导出的作品或章节');
    const whole = item.kind==='book';
    const children = whole ? notes.filter(note=>note.kind==='chapter' && note.parent===id && note.state===0)
        .sort((a,b)=>a.position-b.position || a.id.localeCompare(b.id)) : [item];
    if (!children.length) throw Error('请先为作品添加至少一章');
    const chapters = children.map((note,i)=>({title:title(note.title,'第'+(i+1)+'章'),body:note.body}));
    return {whole,chapters,title:whole?title(item.title,'未命名作品'):chapters[0].title};
}

function writingBytes(book,format) {
    switch (format) {
    case 'txt':
    case 'md': return Buffer.from(bookText(book,format),'utf8');
    case 'epub': return epub(book);
    case 'docx': return docx(book);
    default: throw Error('不支持的文稿格式');
    }
}

async function labelPdfChapters(bytes, chapters) {
    const pdf = await PDFDocument.load(bytes,{updateMetadata:false});
    const outline = pdf.catalog.lookupMaybe(PDFName.of('Outlines'),PDFDict);
    const next = PDFName.of('Next'), title = PDFName.of('Title');
    let entry = outline?.lookupMaybe(PDFName.of('First'),PDFDict);
    for (const chapter of chapters) {
        if (!entry) throw Error('PDF 章节书签生成失败');
        entry.set(title,PDFHexString.fromText(chapter.title));
        entry = entry.lookupMaybe(next,PDFDict);
    }
    if (entry) throw Error('PDF 章节书签数量不匹配');
    return pdf.save({updateFieldAppearances:false});
}

module.exports = {collectWriting,formats,pdfHtml,labelPdfChapters,writingBytes};
