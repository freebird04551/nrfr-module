import { exec, toast } from "./bridge.js";
import { countries, carriers } from "./presets.js";

const CTL = "/data/adb/modules/nrfr_root/nrfrctl";
const STATUS_TIMEOUT_MS = 30000;
const summary = document.querySelector("#summary");
const summaryText = document.querySelector("#summaryText");
const simList = document.querySelector("#simList");
const template = document.querySelector("#simCardTemplate");
const retryButton = document.querySelector("#retryButton");

function encodeBase64Url(value) {
  const bytes = new TextEncoder().encode(value);
  let binary = "";
  bytes.forEach(byte => { binary += String.fromCharCode(byte); });
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}

async function run(args) {
  const command = `${CTL} ${args}`;
  let timeout;
  const result = await Promise.race([
    exec(command),
    new Promise((_, reject) => {
      timeout = setTimeout(() => reject(new Error(`模块命令执行超时：${args}`)), STATUS_TIMEOUT_MS);
    })
  ]).finally(() => clearTimeout(timeout));
  if (result.errno !== 0) {
    let message = result.stderr || result.stdout || `执行失败 (${result.errno})`;
    try { message = JSON.parse(message).error || message; } catch (_) {}
    throw new Error(message.trim());
  }
  return result.stdout.trim();
}

function setSummary(mode, text) {
  summary.className = `summary ${mode}`;
  summaryText.textContent = text;
}

function fillCountrySelect(select, value) {
  select.replaceChildren(...countries.map(([code, name]) => {
    const option = document.createElement("option");
    option.value = code;
    option.textContent = code ? `${name} (${code})` : name;
    return option;
  }));
  select.value = value.toUpperCase();
  if (select.selectedIndex < 0) select.value = "";
}

function fillCarrierPresets(container, country, input) {
  const names = carriers[country] || [];
  container.replaceChildren();
  if (!names.length) {
    const empty = document.createElement("span");
    empty.className = "empty";
    empty.textContent = "该地区暂无预设，可直接输入";
    container.append(empty);
    return;
  }
  names.forEach(name => {
    const button = document.createElement("button");
    button.type = "button";
    button.textContent = name;
    button.addEventListener("click", () => { input.value = name; });
    container.append(button);
  });
}

function setCardBusy(card, busy) {
  card.querySelectorAll("button, input, select").forEach(element => { element.disabled = busy; });
}

function renderSim(sim) {
  const card = template.content.firstElementChild.cloneNode(true);
  card.querySelector(".slot-label").textContent = `SIM ${sim.slot + 1} · SUB ID ${sim.subId}`;
  card.querySelector(".carrier-title").textContent = sim.carrierName || "未知运营商";

  const pill = card.querySelector(".state-pill");
  pill.textContent = sim.overridden ? "已覆盖" : "系统默认";
  pill.classList.toggle("active", sim.overridden);
  card.querySelector(".current-country").textContent = sim.country
    ? sim.country.toUpperCase() : "未覆盖";
  card.querySelector(".current-carrier").textContent = sim.overrideCarrier || "未覆盖";

  const country = card.querySelector(".country-select");
  const carrier = card.querySelector(".carrier-input");
  const presetButtons = card.querySelector(".preset-buttons");
  fillCountrySelect(country, sim.savedCountry || sim.country || "");
  carrier.value = sim.savedCarrier || sim.overrideCarrier || "";
  fillCarrierPresets(presetButtons, country.value, carrier);
  country.addEventListener("change", () => fillCarrierPresets(presetButtons, country.value, carrier));

  card.querySelector(".apply-button").addEventListener("click", async () => {
    const code = country.value ? country.value.toLowerCase() : "-";
    const encodedCarrier = carrier.value.trim() ? encodeBase64Url(carrier.value.trim()) : "-";
    setCardBusy(card, true);
    try {
      const response = JSON.parse(await run(`apply ${sim.slot} ${code} ${encodedCarrier}`));
      toast(response.message || "配置已生效");
      await loadStatus();
    } catch (error) {
      toast(error.message);
    } finally {
      setCardBusy(card, false);
    }
  });

  card.querySelector(".reset-button").addEventListener("click", async () => {
    if (!confirm(`还原 SIM ${sim.slot + 1} 的系统默认配置？`)) return;
    setCardBusy(card, true);
    try {
      const response = JSON.parse(await run(`reset ${sim.slot}`));
      toast(response.message || "已还原");
      await loadStatus();
    } catch (error) {
      toast(error.message);
    } finally {
      setCardBusy(card, false);
    }
  });
  return card;
}

async function loadStatus() {
  retryButton.hidden = true;
  setSummary("", "正在读取 SIM…");
  try {
    const status = JSON.parse(await run("status"));
    simList.replaceChildren(...status.sims.map(renderSim));
    if (!status.sims.length) {
      const empty = document.createElement("div");
      empty.className = "sim-card empty-state";
      empty.textContent = "未发现活动 SIM，请确认电话服务已经启动。";
      simList.append(empty);
    }
    setSummary("ready", `运行正常 · Android ${status.sdk} · ${status.sims.length} 张 SIM`);
  } catch (error) {
    simList.replaceChildren();
    setSummary("error", error.message);
    retryButton.hidden = false;
  }
}

retryButton.addEventListener("click", loadStatus);
loadStatus();
