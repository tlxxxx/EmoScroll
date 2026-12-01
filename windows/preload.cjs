const {contextBridge, ipcRenderer} = require('electron');
contextBridge.exposeInMainWorld('journal', {
    call: (action, payload) => ipcRenderer.invoke('journal', action, payload),
    onClose: callback => ipcRenderer.on('journal:close', () => callback())
});
