let callbackId = 0;

export function exec(command) {
  return new Promise((resolve, reject) => {
    const callback = `nrfr_exec_${Date.now()}_${callbackId++}`;
    const cleanup = () => { delete window[callback]; };

    window[callback] = (errno, stdout, stderr) => {
      cleanup();
      resolve({ errno, stdout: stdout || "", stderr: stderr || "" });
    };

    try {
      if (!window.ksu || typeof window.ksu.exec !== "function") {
        throw new Error("当前管理器未提供模块命令接口，请更新 KernelSU 或 APatch");
      }
      window.ksu.exec(command, "{}", callback);
    } catch (error) {
      cleanup();
      reject(error);
    }
  });
}

export function toast(message) {
  try {
    if (window.ksu && typeof window.ksu.toast === "function") window.ksu.toast(message);
  } catch (_) {}
}
