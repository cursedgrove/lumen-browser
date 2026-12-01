// Lumen Bridge content script.
// Runs in every top-level page. Talks to the Android app over a native port.
//  - App -> page {type:"getSelection"}  => page replies {type:"selection", text, url, title}
//  - App -> page {type:"insert", text}  => (on claude.ai) types text into the message box
(() => {
  let port;
  try {
    port = browser.runtime.connectNative("browser");
  } catch (e) {
    return;
  }

  function findEditor() {
    return (
      document.querySelector('div.ProseMirror[contenteditable="true"]') ||
      document.querySelector('[contenteditable="true"]') ||
      document.querySelector("textarea")
    );
  }

  function currentText(el) {
    return el.tagName === "TEXTAREA" ? el.value : el.innerText;
  }

  function insert(text) {
    const el = findEditor();
    if (!el) return false;
    el.focus();
    const before = currentText(el);

    if (el.tagName === "TEXTAREA") {
      el.value = (el.value ? el.value + "\n" : "") + text;
      el.dispatchEvent(new Event("input", { bubbles: true }));
      return true;
    }

    // Move the caret to the end of the editor.
    const sel = window.getSelection();
    const range = document.createRange();
    range.selectNodeContents(el);
    range.collapse(false);
    sel.removeAllRanges();
    sel.addRange(range);

    // 1) Synthetic paste: rich editors handle multi-line text best this way.
    try {
      const dt = new DataTransfer();
      dt.setData("text/plain", text);
      el.dispatchEvent(
        new ClipboardEvent("paste", { clipboardData: dt, bubbles: true, cancelable: true })
      );
    } catch (e) {}
    if (currentText(el) !== before) return true;

    // 2) Fallback: execCommand insertText.
    try {
      document.execCommand("insertText", false, text);
    } catch (e) {}
    return currentText(el) !== before;
  }

  port.onMessage.addListener((msg) => {
    if (!msg || !msg.type) return;
    if (msg.type === "getSelection") {
      const s = window.getSelection();
      port.postMessage({
        type: "selection",
        text: s ? s.toString() : "",
        url: location.href,
        title: document.title || "",
      });
    } else if (msg.type === "insert") {
      // The editor can take a moment to mount right after a page load.
      let tries = 0;
      const attempt = () => {
        if (insert(msg.text || "")) {
          port.postMessage({ type: "inserted", ok: true });
        } else if (++tries < 20) {
          setTimeout(attempt, 250);
        } else {
          port.postMessage({ type: "inserted", ok: false, text: msg.text || "" });
        }
      };
      attempt();
    }
  });
})();
