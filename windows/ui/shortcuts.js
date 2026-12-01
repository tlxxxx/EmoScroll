'use strict';

const markdownShortcuts = (() => {
    const examples = [
        ['heading','标题','# 章节标题'],
        ['emphasis','强调','**粗体**  *斜体*  ~~删除~~  ==高亮=='],
        ['quote','引用','> 一段引文'],
        ['list','列表','- 一条记录\n- 另一条记录'],
        ['tasks','任务列表','- [x] 已完成\n- [ ] 待完成'],
        ['table','表格','| 章节 | 进度 |\n| --- | --- |\n| 序章 | 草稿 |'],
        ['footnote','脚注','注释示例[^a]\n\n[^a]: 注释内容'],
        ['code','代码块','```text\n原样显示\n```'],
        ['math','公式','行内 $a^2+b^2=c^2$'],
        ['toc','目录','[toc]']
    ];
    const commands = new Map([['help','打开语法提示'],...examples.map(([id,name])=>[id,'插入'+name])]);
    const modifiers = ['Ctrl','Alt','Shift'];
    const mainKey = /^(?:[A-Z0-9]|F(?:[1-9]|1[0-9]|2[0-4]))$/;
    const systemKeys = new Set([
        'Alt+F4','Alt+Tab','Alt+Shift+Tab','Alt+Esc','Alt+Shift+Esc','Alt+Space',
        'Ctrl+Esc','Ctrl+Shift+Esc','Ctrl+Alt+Delete','Alt+F10'
    ]);
    const editorKeys = new Set([
        ...Array.from('ABCDEGHIJKLMNOPQRUVXYZ',key=>'Ctrl+'+key),
        ...Array.from('BCDEFGHIJLOPRUVXZ',key=>'Ctrl+Shift+'+key),
        ...Array.from('123456789',key=>'Ctrl+Alt+'+key),
        'Alt+F','Alt+E','Alt+V','Alt+W','Alt+H','Ctrl+Alt+Shift+I'
    ]);

    function normalize(value) {
        if (typeof value!=='string' || value.length>60) throw Error('请输入一组快捷键');
        if (!value.trim()) return '';
        const parts=value.trim().toLowerCase().split('+').map(part=>part.trim());
        if (parts.some(part=>/^(?:win|windows|super|meta|cmd|command)$/.test(part)))
            throw Error('Windows 徽标键组合由系统保留');
        const rawKey=parts.pop();
        const key=({escape:'Esc',esc:'Esc',tab:'Tab',space:'Space',delete:'Delete',del:'Delete'})[rawKey] || rawKey.toUpperCase();
        const keys=modifiers.filter(modifier=>parts.includes(modifier.toLowerCase()));
        if (keys.length!==parts.length) throw Error('每项命令只能设置一组快捷键，修饰键不能重复');
        const accelerator=[...keys,key].join('+');
        if (key==='F12'||systemKeys.has(accelerator)) throw Error('该快捷键由 Windows 系统保留');
        if (key==='F11'||key==='Esc'||(keys.includes('Ctrl')&&/^[NS]$/.test(key)))
            throw Error('该快捷键与心事卷轴已有快捷键冲突');
        if ((!keys.includes('Ctrl')&&!keys.includes('Alt'))||!mainKey.test(key))
            throw Error('请用 Ctrl 或 Alt 搭配字母、数字或功能键，可加 Shift');
        if (editorKeys.has(accelerator)) throw Error('该快捷键与编辑器或应用菜单冲突');
        return accelerator;
    }

    function fromEvent(event) {
        if (event.metaKey||event.isComposing||event.getModifierState('AltGraph')||
            event.location===3||(!event.ctrlKey&&!event.altKey)) return '';
        let key=event.key.toUpperCase();
        if (event.shiftKey&&/^Digit[0-9]$/.test(event.code)) key=event.code.slice(-1);
        if (!mainKey.test(key)) return '';
        return [event.ctrlKey&&'Ctrl',event.altKey&&'Alt',event.shiftKey&&'Shift',key].filter(Boolean).join('+');
    }

    return {examples,commands,normalize,fromEvent};
})();

if (typeof module!=='undefined') module.exports=markdownShortcuts;
