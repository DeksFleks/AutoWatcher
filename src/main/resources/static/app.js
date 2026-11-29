"use strict";

const $ = id => document.getElementById(id);
const state = { csrf: "", demo: false, profiles: [], selected: "", tab: "profiles", view: 0, edit: 0, profileSnapshot: null };
const sources = {
  AVITO: "Авито", AUTO_RU: "Авто.ру", DROM: "Дром", AVTOMIR: "Автомир", TTS: "ТТС",
  MAJOR: "Major Expert", BORISHOF: "БорисХоф", MAXIMUM: "Максимум", FAKE: "Демо"
};
const views = {
  profiles: ["Фильтры поиска", "Сохраняй критерии и получай новые совпадения в Telegram."],
  results: ["Объявления", "Результаты по текущим критериям выбранного фильтра."],
  history: ["История проверок", "Страницы, ошибки площадок и доставка уведомлений."],
  settings: ["Настройки", "Подключение Telegram и срок хранения объявлений."]
};
const statuses = {
  MATCH: "Подходит", UNKNOWN: "Недостаточно данных", NO_MATCH: "Не подходит",
  SUCCEEDED: "Успешно", FAILED: "Ошибка", RUNNING: "Выполняется", PARTIAL: "Частично",
  INTERRUPTED: "Прервано", PENDING: "В очереди", DELIVERED: "Доставлено",
  DEAD: "Нужен повтор", SKIPPED: "Пропущено"
};
const outboxErrors = {
  TELEGRAM_400: "Проверь параметры сообщения.",
  TELEGRAM_401: "Telegram отклонил токен.",
  TELEGRAM_403: "Бот не может писать в этот чат.",
  TELEGRAM_429: "Telegram ограничил частоту отправки.",
  TELEGRAM_NETWORK_ERROR: "Нет соединения с Telegram.",
  FILTER_CHANGED: "Объявление больше не подходит под фильтр."
};
const numericFields = ["yearFrom", "yearTo", "priceFrom", "priceTo", "mileageTo"];
const textFields = ["brand", "model", "region"];
const number = value => Number(value).toLocaleString("ru-RU");
const plural = new Intl.PluralRules("ru-RU");
const cards = { one: "карточка", few: "карточки", many: "карточек", other: "карточки" };
const date = value => new Date(value).toLocaleString("ru-RU", { dateStyle: "short", timeStyle: "short" });

function element(tag, text, cls) {
  const el = document.createElement(tag);
  if (text !== undefined) el.textContent = text;
  if (cls) el.className = cls;
  return el;
}

function icon(name) {
  const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
  const use = document.createElementNS(svg.namespaceURI, "use");
  svg.setAttribute("class", "icon");
  svg.setAttribute("aria-hidden", "true");
  use.setAttribute("href", "#icon-" + name);
  svg.append(use);
  return svg;
}

function notice(message, error = false) {
  const box = $("notice");
  box.textContent = message;
  box.hidden = !message;
  box.classList.toggle("error", error);
}

async function api(path, method = "GET", body) {
  const headers = method === "GET" ? {} : { "Content-Type": "application/json", "X-AutoWatcher-CSRF": state.csrf };
  const response = await fetch("/api/v1" + path, {
    method, headers, body: body === undefined ? undefined : JSON.stringify(body)
  });
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}));
    throw new Error(problem.detail || "Запрос не выполнен (" + response.status + ")");
  }
  const text = await response.text();
  return text ? JSON.parse(text) : null;
}

async function action(fn) {
  try { await fn(); }
  catch (error) { notice(error.message, true); }
}

function button(text, fn, cls, glyph) {
  const button = element("button", text, cls);
  button.type = "button";
  if (glyph) button.prepend(icon(glyph));
  button.addEventListener("click", () => action(fn));
  return button;
}

function status(code) {
  const tone = ["FAILED", "DEAD", "INTERRUPTED"].includes(code) ? " fail"
    : ["UNKNOWN", "PENDING", "RUNNING", "PARTIAL"].includes(code) ? " warn"
      : ["NO_MATCH", "SKIPPED"].includes(code) ? " neutral" : "";
  return element("span", statuses[code] || code, "status" + tone);
}

function empty(container, text) {
  container.replaceChildren(element("div", text, "empty"));
}

function externalLink(label, address, cls) {
  try {
    const url = new URL(address);
    if (url.protocol !== "https:" || url.username || url.password) return element("span", label);
    const link = element("a", label, cls);
    link.href = url.href;
    link.target = "_blank";
    link.rel = "noreferrer";
    return link;
  } catch {
    return element("span", label);
  }
}

function profilePath(id = state.selected) {
  return "/profiles/" + id;
}

function selectProfile(id) {
  if (state.selected !== id) state.view++;
  state.selected = id;
  for (const name of ["results-profile", "history-profile"]) $(name).value = id;
  const enabled = state.profiles.some(profile => profile.id === id && profile.enabled);
  $("check-selected").disabled = !enabled;
  $("retry-notifications").disabled = !id;
}

async function refreshProfiles() {
  const profiles = await api("/profiles");
  const snapshot = JSON.stringify(profiles);
  if (snapshot === state.profileSnapshot) return;
  state.profileSnapshot = snapshot;
  state.profiles = profiles;
  $("profile-count").textContent = profiles.length;
  $("active-count").textContent = profiles.filter(profile => profile.enabled).length;
  $("source-count").textContent = new Set(profiles.flatMap(profile => profile.sources).filter(source => source !== "FAKE")).size;
  $("empty-profiles").hidden = profiles.length > 0;
  $("profile-list").replaceChildren(...profiles.map(profileCard));

  for (const name of ["results-profile", "history-profile"]) {
    const select = $(name);
    select.replaceChildren(...profiles.map(profile => {
      const option = element("option", profile.name);
      option.value = profile.id;
      return option;
    }));
    select.disabled = profiles.length === 0;
  }
  const exists = profiles.some(profile => profile.id === state.selected);
  selectProfile(exists ? state.selected : profiles[0]?.id || "");
}

function profileCard(profile) {
  const card = element("article", undefined, "card profile-card");
  const top = element("div", undefined, "topline");
  const tags = element("div", undefined, "source-tags");
  tags.append(...profile.sources.map(source => element("span", sources[source] || source, "tag")));
  top.append(tags, element("span", profile.enabled ? "Активен" : "На паузе",
    profile.enabled ? "status" : "status neutral"));
  card.append(top, element("h3", profile.name));

  const c = profile.criteria;
  const criteria = element("dl", undefined, "criteria");
  const fields = [
    ["Автомобиль", [c.brand, c.model].filter(Boolean).join(" ")],
    ["Год", range(c.yearFrom, c.yearTo, "", String)],
    ["Бюджет", range(c.priceFrom, c.priceTo, " ₽")],
    ["Пробег", range(null, c.mileageTo, " км")],
    ["Регион", c.region]
  ];
  for (const [label, value] of fields) {
    if (!value) continue;
    const row = element("div", undefined, "criterion");
    row.append(element("dt", label), element("dd", value));
    criteria.append(row);
  }
  if (criteria.children.length) card.append(criteria);
  else card.append(element("p", "Все автомобили на выбранных площадках"));

  const controls = element("div", undefined, "actions");
  const check = button("Проверить", () => queueCheck(profile.id), "primary", "play");
  check.disabled = !profile.enabled;
  controls.append(check, button("Изменить", () => editProfile(profile), "", "edit"),
    button(profile.enabled ? "Пауза" : "Включить", async () => {
      await api(profilePath(profile.id) + "/status", "PATCH", { enabled: !profile.enabled });
      await refreshProfiles();
    }),
    button("Удалить", async () => {
      if (!confirm("Удалить фильтр «" + profile.name + "» и его историю?")) return;
      await api(profilePath(profile.id), "DELETE");
      await refreshProfiles();
    }, "danger"));
  card.append(controls);
  return card;
}

function range(min, max, unit = "", format = number) {
  if (min != null && max != null) return format(min) + "–" + format(max) + unit;
  if (min != null) return "от " + format(min) + unit;
  if (max != null) return "до " + format(max) + unit;
  return "";
}

async function queueCheck(id) {
  await api(profilePath(id) + "/checks/queue", "POST");
  selectProfile(id);
  notice("Проверка в очереди. Ход проверки виден в истории.");
}

async function editProfile(profile) {
  const request = ++state.edit;
  const config = profile ? await api(profilePath(profile.id) + "/monitoring") : null;
  if (request !== state.edit || state.tab !== "profiles") return;
  const form = $("profile-form");
  form.reset();
  form.hidden = false;
  $("editor-title").textContent = profile ? "Изменить фильтр" : "Новый фильтр";

  form.elements.id.value = profile?.id || "";
  form.elements.name.value = profile?.name || "";
  for (const key of [...textFields, ...numericFields]) form.elements[key].value = profile?.criteria[key] ?? "";
  const selection = profile?.sources || [state.demo ? "FAKE" : "AVITO"];
  for (const input of form.querySelectorAll('input[name="source"]')) input.checked = selection.includes(input.value);
  form.elements.intervalMinutes.value = config ? config.intervalSeconds / 60 : 5;
  form.elements.scheduled.checked = Boolean(config?.scheduled);
  form.elements.avitoUrl.value = config?.avitoUrl || "";
  form.elements.autoRuUrl.value = config?.autoRuUrl || "";
  form.querySelector("details").open = Boolean(config?.avitoUrl || config?.autoRuUrl);
  form.elements.name.focus({ preventScroll: true });
  form.scrollIntoView({ block: "nearest" });
}

async function saveProfile(event) {
  event.preventDefault();
  const form = event.currentTarget;
  const submit = form.querySelector('button[type="submit"]');
  submit.disabled = true;
  try {
    const criteria = {};
    for (const key of textFields) criteria[key] = form.elements[key].value.trim() || null;
    for (const key of numericFields) criteria[key] = form.elements[key].value === "" ? null : Number(form.elements[key].value);
    if (criteria.yearFrom != null && criteria.yearTo != null && criteria.yearFrom > criteria.yearTo)
      throw new Error("Начальный год не может быть больше конечного.");
    if (criteria.priceFrom != null && criteria.priceTo != null && criteria.priceFrom > criteria.priceTo)
      throw new Error("Нижняя граница цены не может быть больше верхней.");
    const selectedSources = [...form.querySelectorAll('input[name="source"]:checked')].map(input => input.value);
    if (!selectedSources.length) throw new Error("Выбери хотя бы одну площадку.");

    const config = {
      intervalSeconds: Math.round(Number(form.elements.intervalMinutes.value) * 60),
      scheduled: form.elements.scheduled.checked,
      avitoUrl: searchUrl(form.elements.avitoUrl.value, "avito.ru"),
      autoRuUrl: searchUrl(form.elements.autoRuUrl.value, "auto.ru")
    };
    const id = form.elements.id.value;
    const saved = await api(id ? profilePath(id) : "/profiles", id ? "PUT" : "POST", {
      name: form.elements.name.value.trim(), criteria, sources: selectedSources
    });
    form.elements.id.value = saved.id;
    await api(profilePath(saved.id) + "/monitoring", "PUT", config);
    form.hidden = true;
    await refreshProfiles();
    selectProfile(saved.id);
    notice("Фильтр сохранён.");
  } catch (error) {
    notice(error.message, true);
  } finally {
    submit.disabled = false;
  }
}

function searchUrl(value, host) {
  const text = value.trim();
  if (!text) return null;
  const parsed = new URL(text);
  if (parsed.protocol !== "https:" || ![host, "www." + host].includes(parsed.hostname)
      || parsed.port || parsed.username || parsed.password || parsed.hash) {
    throw new Error("Проверь HTTPS-ссылку поиска на " + host + ".");
  }
  return parsed.href;
}

async function refreshResults() {
  const list = $("result-list");
  if (!state.selected) {
    empty(list, "Создай фильтр, чтобы увидеть объявления.");
    return;
  }
  const view = ++state.view;
  const result = $("results-status").value;
  const rows = await api(profilePath() + "/results" + (result ? "?result=" + result : ""));
  if (state.tab !== "results" || view !== state.view) return;
  if (!rows.length) {
    empty(list, "Здесь пока нет объявлений. Запусти проверку или выбери «Все проверенные».");
    return;
  }
  list.replaceChildren(...rows.map(resultCard));
}

function resultCard(row) {
  const result = element("article", undefined, "card result");
  const body = element("div");
  const title = element("h3");
  title.append(externalLink(row.title, row.url));
  const details = [sources[row.source] || row.source,
    row.year ? row.year + " г." : null,
    row.mileage == null ? null : number(row.mileage) + " км", row.region].filter(Boolean).join(" · ");
  body.append(status(row.result), title, element("p", details, "result-meta"),
    element("p", "Проверено " + date(row.checked_at), "result-date"));
  const priceText = row.price == null ? "Цена не указана" : number(row.price) + " ₽";
  result.append(body, element("div", priceText, row.price == null ? "price missing" : "price"));
  return result;
}

function table(container, headers, rows) {
  const wrap = element("div", undefined, "table-wrap");
  wrap.tabIndex = 0;
  wrap.setAttribute("role", "region");
  wrap.setAttribute("aria-label", headers.includes("Площадка") ? "История по площадкам" : "Очередь уведомлений");
  const table = element("table");
  const head = table.createTHead().insertRow();
  for (const title of headers) {
    const cell = element("th", title);
    cell.scope = "col";
    head.append(cell);
  }
  const body = table.createTBody();
  for (const row of rows) {
    const tr = body.insertRow();
    for (const cell of row) tr.insertCell().append(cell instanceof Node ? cell : String(cell ?? "—"));
  }
  wrap.append(table);
  container.replaceChildren(wrap);
}

function runDetail(run) {
  const details = element("div");
  if (run.pages_read != null) {
    const size = number(run.listings_seen) + " " + cards[plural.select(run.listings_seen)];
    details.append(element("div", run.pages_read + " стр. · " + size, "run-stat"));
    if (run.notifications_queued > 0) details.append(element("p", "В очередь: " + run.notifications_queued));
  }
  if (run.error_message) {
    const message = run.error_message.replace(/\b\d{4}-\d{2}-\d{2}T[\d:.]+Z\b/g, date);
    details.append(element("p", message));
  }
  return details;
}

async function refreshHistory() {
  if (!state.selected) {
    empty($("run-list"), "Создай фильтр, чтобы запустить проверку.");
    $("outbox-list").replaceChildren();
    $("manual-search").hidden = true;
    return;
  }
  const view = ++state.view;
  const path = profilePath();
  const [runs, outbox, links] = await Promise.all([
    api(path + "/runs"), api(path + "/outbox"), api(path + "/source-links")
  ]);
  if (state.tab !== "history" || view !== state.view) return;

  const anchors = Object.entries(links).map(([key, url]) => {
    const anchor = externalLink(sources[key] || key, url, "link-button");
    anchor.append(icon("arrow"));
    return anchor;
  });
  $("source-links").replaceChildren(...anchors);
  $("manual-search").hidden = anchors.length === 0;

  if (runs.length) {
    table($("run-list"), ["Когда", "Площадка", "Статус", "Подробности"], runs.map(run => [
      date(run.started_at), sources[run.source] || run.source, status(run.status), runDetail(run)
    ]));
  } else empty($("run-list"), "Проверок пока нет.");

  if (outbox.length) {
    table($("outbox-list"), ["Объявление", "Канал", "Статус", "Попытки", "Следующая отправка", "Подробности"],
      outbox.map(item => [
        item.title, item.channel === "TELEGRAM" ? "Telegram" : "Демо", status(item.status), item.attempts,
        item.status === "PENDING" && item.attempts > 0 ? date(item.next_attempt_at) : "—",
        outboxErrors[item.error_code] || item.error_code
      ]));
  } else empty($("outbox-list"), "Очередь уведомлений пуста.");
}

async function refreshSettings(includeRetention = true) {
  const settings = await api("/settings");
  if (state.tab !== "settings") return;
  $("telegram-status").textContent = settings.telegramStatus;
  $("telegram-status").classList.toggle("ready", settings.telegramConnected);
  $("telegram-test").disabled = !settings.telegramConnected || $("telegram-test").dataset.sending === "true";
  $("pair-again").disabled = !settings.telegramConfigured || settings.telegramConnected;
  $("disconnect-telegram").disabled = !settings.telegramConfigured;
  if (settings.telegramConnected) $("pairing").hidden = true;
  if (includeRetention) $("retention-form").elements.days.value = settings.retentionDays;
}

function showPair(value) {
  $("pair-command").textContent = value.command;
  $("pairing").hidden = false;
  notice("Команда привязки готова. Отправь её своему боту.");
}

async function refreshView() {
  if (state.tab === "results") await refreshResults();
  if (state.tab === "history") await refreshHistory();
  if (state.tab === "settings") await refreshSettings();
}

async function switchTab(tab) {
  state.tab = tab;
  state.view++;
  for (const section of document.querySelectorAll(".panel")) section.hidden = section.id !== tab;
  for (const button of document.querySelectorAll("nav button")) {
    if (button.dataset.tab === tab) button.setAttribute("aria-current", "page");
    else button.removeAttribute("aria-current");
  }
  $("page-header").classList.toggle("hero", tab === "profiles");
  [$("page-title").textContent, $("subtitle").textContent] = views[tab];
  await refreshView();
}

function click(id, fn) {
  $(id).addEventListener("click", () => action(fn));
}

function submit(id, fn) {
  $(id).addEventListener("submit", event => {
    event.preventDefault();
    const form = event.currentTarget;
    action(() => fn(form));
  });
}

for (const item of document.querySelectorAll("nav button"))
  item.addEventListener("click", () => action(() => switchTab(item.dataset.tab)));
for (const name of ["results-profile", "history-profile"])
  $(name).addEventListener("change", event => {
    selectProfile(event.currentTarget.value);
    action(refreshView);
  });
$("results-status").addEventListener("change", () => action(refreshResults));
$("profile-form").addEventListener("submit", saveProfile);

click("new-profile", () => editProfile(null));
click("cancel-edit", () => {
  state.edit++;
  $("profile-form").hidden = true;
  $("new-profile").focus();
});
click("check-selected", () => queueCheck(state.selected));
click("refresh-history", refreshHistory);
click("retry-notifications", async () => {
  await api(profilePath() + "/outbox/retry", "POST");
  notice("Неудачные отправки возвращены в очередь.");
  await refreshHistory();
});
submit("telegram-form", async form => {
  showPair(await api("/settings/telegram", "PUT", { token: form.elements.token.value }));
  form.reset();
  await refreshSettings();
});
click("telegram-test", async () => {
  const test = $("telegram-test");
  test.dataset.sending = "true";
  test.disabled = true;
  try {
    await api("/settings/telegram/test", "POST");
    notice("Telegram принял тестовую карточку. Проверь личный чат с ботом.");
  } finally {
    delete test.dataset.sending;
    test.disabled = false;
  }
});
click("pair-again", async () => showPair(await api("/settings/telegram/pair", "POST")));
click("disconnect-telegram", async () => {
  await api("/settings/telegram", "DELETE");
  $("pairing").hidden = true;
  await refreshSettings();
  notice("Telegram отключён.");
});
click("copy-pair", async () => {
  await navigator.clipboard.writeText($("pair-command").textContent);
  notice("Команда скопирована.");
});
submit("retention-form", async form => {
  await api("/settings/retention", "PUT", { days: Number(form.elements.days.value) });
  notice("Срок хранения сохранён.");
});

async function update() {
  try {
    if (!state.csrf) {
      const session = await api("/session");
      state.csrf = session.csrfToken;
      state.demo = session.demo;
      $("fake-option").hidden = !state.demo;
    }
    if ($("profile-form").hidden) await refreshProfiles();
    if (state.tab === "settings") await refreshSettings(false);
    else await refreshView();
    $("connection").classList.add("ready");
    $("connection").classList.remove("offline");
    $("connection-label").textContent = state.demo ? "Демо-режим" : "Локально";
  } catch (error) {
    $("connection").classList.remove("ready");
    $("connection").classList.add("offline");
    $("connection-label").textContent = "Связь потеряна";
    notice(error.message, true);
  } finally {
    setTimeout(update, 5000);
  }
}
update();
