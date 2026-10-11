// Runs in the page's MAIN world on linkedin.com: content.js lives in an isolated world and cannot see what the
// page copies to the clipboard. This reports every text the page copies (all clipboard APIs) back through a DOM
// event, which is how "Copy link to post" yields a real post permalink. Filtering happens in content.js.
(() => {
  const COPIED_TEXT_EVENT = 'jobsearcher:linkedin-copied-link';

  function report(text) {
    if (typeof text === 'string' && text.trim()) {
      window.dispatchEvent(new CustomEvent(COPIED_TEXT_EVENT, { detail: text.trim() }));
    }
  }

  if (window.Clipboard && Clipboard.prototype.writeText) {
    const originalWriteText = Clipboard.prototype.writeText;
    Clipboard.prototype.writeText = function (text) {
      report(text);
      return originalWriteText.call(this, text);
    };
  }

  if (window.Clipboard && Clipboard.prototype.write) {
    const originalWrite = Clipboard.prototype.write;
    Clipboard.prototype.write = function (items) {
      for (const item of items || []) {
        if (item.types && item.types.includes('text/plain')) item.getType('text/plain').then((blob) => blob.text()).then(report).catch(() => {});
      }
      return originalWrite.call(this, items);
    };
  }

  if (window.DataTransfer && DataTransfer.prototype.setData) {
    const originalSetData = DataTransfer.prototype.setData;
    DataTransfer.prototype.setData = function (format, data) {
      if (/^text\/(plain|uri-list)$/i.test(format)) report(data);
      return originalSetData.call(this, format, data);
    };
  }

  const originalExecCommand = document.execCommand;
  document.execCommand = function (command, ...args) {
    if (String(command).toLowerCase() === 'copy') {
      const active = document.activeElement;
      report(active && typeof active.value === 'string' ? active.value : String(document.getSelection()));
    }
    return originalExecCommand.call(this, command, ...args);
  };
})();
