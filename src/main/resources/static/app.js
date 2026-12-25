"use strict";
const id = (k) => document.getElementById(k),
  v = (k) => id(k).value,
  show = (k, s) => (id(k).textContent = s);
let timer, last, ws, activeFile, dl;
function toast(message) {
  show("toast", message);
  id("toast").hidden = false;
  clearTimeout(timer);
  timer = setTimeout(() => (id("toast").hidden = true), 3700);
}
const el = (tag, text, cls) => {
  let t = document.createElement(tag);
  t.textContent = text || "";
  if (cls) t.className = cls;
  return t;
};
function btn(label, fn, cls = "ghost") {
  let b = el("button", label, cls);
  b.onclick = () => run(b, fn);
  return b;
}
async function run(b, fn) {
  b.disabled = true;
  try {
    await fn();
  } catch (err) {
    toast(err.message);
  } finally {
    b.disabled = false;
  }
}
async function api(url, data, method) {
  const r = await fetch("/api/" + url, {
    method: method || (data == null ? "GET" : "POST"),
    headers: { "Content-Type": "application/json", "X-Lingua": "1" },
    body: data == null ? undefined : JSON.stringify(data),
  });
  let text = await r.text(),
    obj = text ? JSON.parse(text) : null;
  if (!r.ok) throw new Error(obj?.message || "操作未完成，请稍后重试。");
  return obj;
}
function account(w) {
  show("account", w.plan + " · " + w.balance + " 点");
}
async function settings() {
  const s = await api("settings");
  account(s.account);
  id("cloudWrap").hidden = !s.cloud;
  if (!s.cloud) id("cloud").checked = false;
  show("searchStatus", s.search ? "Elasticsearch 译例库已连接" : "本地译例库");
}
const lang = { zh: "中文", ja: "日语", ko: "韩语", en: "英语" };
const direction = (t) => lang[t.src] + " → " + lang[t.dst];
const date = (n) => new Date(n).toLocaleString("zh-CN", { hour12: false });
async function nav(n) {
  document
    .querySelectorAll(".nav")
    .forEach((e) => e.classList.toggle("active", e.dataset.page === n));
  document
    .querySelectorAll(".page")
    .forEach((e) => (e.hidden = e.id !== "page-" + n));
  if (n === "terms") await terms();
  if (n === "billing") await billing();
  if (n === "history") await history();
}
document
  .querySelectorAll(".nav")
  .forEach(
    (b) =>
      (b.onclick = () => nav(b.dataset.page).catch((e) => toast(e.message))),
  );
function cost() {
  const n = Array.from(v("input").trim()).length;
  show("count", n + " / 2000");
  show("textCost", "预计消耗 " + Math.max(1, Math.ceil(n / 100)) + " 点");
}
id("input").oninput = cost;
id("example").onclick = () => {
  id("src").value = "zh";
  id("dst").value = "en";
  id("input").value = "欢迎使用智能翻译助手。我喜欢学习外语。";
  cost();
};
id("swap").onclick = () => {
  let s = v("src");
  if (s === "auto") s = last?.src || (v("dst") === "zh" ? "en" : "zh");
  id("src").value = v("dst");
  id("dst").value = s;
  if (last) {
    id("input").value = last.translated;
    cost();
    last = null;
    show("output", "等待翻译");
    id("copy").disabled = id("remember").disabled = true;
    show("issues", "");
    show("engine", "");
    id("refs").hidden = true;
  }
};
id("translate").onclick = () =>
  run(id("translate"), async () => {
    if (!v("input").trim()) throw Error("请先输入文字。");
    show("translate", "翻译中…");
    try {
      const r = await api("translate", {
        text: v("input"),
        src: v("src"),
        dst: v("dst"),
        cloud: id("cloud").checked,
      });
      last = r.entry;
      show("output", last.translated);
      id("output").classList.remove("empty");
      show("engine", last.engine + (r.cached ? " · 已命中缓存" : ""));
      show("issues", last.issues || "规则检查未发现异常");
      id("issues").style.color = last.issues ? "#b05818" : "#14805d";
      id("copy").disabled = id("remember").disabled = false;
      const refs = [
        ...r.matches,
        ...r.examples.map((e) => e.original + " → " + e.translated),
      ];
      id("refs").hidden = !refs.length;
      show("refs", "本次术语与参考译例\n" + refs.join("\n"));
      await settings();
    } finally {
      show("translate", "翻译 →");
    }
  });
id("copy").onclick = () =>
  run(id("copy"), async () => {
    await navigator.clipboard.writeText(last.translated);
    toast("译文已复制");
  });
id("remember").onclick = () =>
  run(id("remember"), async () => {
    if (
      confirm(
        "保存为本地译例？启用云端翻译时，相关译例可能随请求发送至通义千问。",
      )
    ) {
      await api("history/" + last.id + "/remember", {});
      toast("已加入译例库");
    }
  });
const drop = id("drop");
function selectFile(f) {
  if (!f) return;
  activeFile = f;
  show("fileinfo", f.name + " · " + Math.ceil(f.size / 1024) + " KB");
  id("docmsg").replaceChildren();
}
drop.onclick = (e) => {
  if (e.target !== id("file")) id("file").click();
};
drop.onkeydown = (e) => {
  if (e.key === "Enter") id("file").click();
};
drop.ondragover = (e) => e.preventDefault();
drop.ondrop = (e) => {
  e.preventDefault();
  selectFile(e.dataTransfer.files[0]);
};
id("file").onchange = (e) => selectFile(e.target.files[0]);
id("document").onclick = () =>
  run(id("document"), async () => {
    const f = activeFile;
    if (!f || !/\.(docx|xlsx|pdf)$/i.test(f.name) || f.size > 5242880)
      throw Error("请选择 5 MB 以内的 DOCX、XLSX 或 PDF。");
    const form = new FormData();
    form.set("file", f);
    form.set("src", v("docsrc"));
    form.set("dst", v("docdst"));
    show("docmsg", "正在本机解析并翻译，请稍候…");
    const r = await fetch("/api/document", {
      method: "POST",
      body: form,
      headers: { "X-Lingua": "1" },
    });
    if (!r.ok) {
      show("docmsg", (await r.json()).message || "文档转换失败");
      return;
    }
    if (dl) URL.revokeObjectURL(dl);
    dl = URL.createObjectURL(await r.blob());
    const link = el("a", "重新下载");
    link.href = dl;
    link.download = "译文-" + f.name;
    show(
      "docmsg",
      "已翻译 " +
        r.headers.get("X-Blocks") +
        " 个文本块，" +
        r.headers.get("X-Warnings") +
        " 处需复核，消耗 " +
        r.headers.get("X-Points") +
        " 点。",
    );
    id("docmsg").append(link);
    link.click();
    await settings();
  });
function bubble(text, cls) {
  const b = el("div", text, "bubble " + cls);
  id("chatbody").append(b);
  id("chatbody").scrollTop = id("chatbody").scrollHeight;
}
function reverse(a, b) {
  let x = v(a);
  id(a).value = v(b);
  id(b).value = x;
}
id("reverse").onclick = () => reverse("chatsrc", "chatdst");
id("chatgo").onclick = () => {
  const text = v("chatinput").trim();
  if (!text) return;
  const q = { text, src: v("chatsrc"), dst: v("chatdst") };
  if (q.src === q.dst) {
    toast("请选择不同的对话语言。");
    return;
  }
  const go = id("chatgo");
  go.disabled = true;
  const send = () => {
    bubble(lang[q.src] + " · " + text, "me");
    ws.send(JSON.stringify(q));
    id("chatinput").value = "";
  };
  if (ws?.readyState === 1) {
    send();
    return;
  }
  ws = new WebSocket(
    (location.protocol === "https:" ? "wss://" : "ws://") +
      location.host +
      "/conversation",
  );
  ws.onopen = send;
  ws.onclose = () => {
    if (go.disabled) toast("连接已断开，请重新发送。");
    go.disabled = false;
  };
  ws.onmessage = (e) => {
    let r = JSON.parse(e.data);
    go.disabled = false;
    bubble(
      r.message ||
        lang[r.entry.dst] +
          " · " +
          r.entry.translated +
          (r.entry.issues ? "\n请复核 · " + r.entry.issues : ""),
      "reply",
    );
    settings();
  };
};
id("chatinput").onkeydown = (e) => {
  if (e.key === "Enter" && !e.isComposing) id("chatgo").click();
};
function row(table, ...cells) {
  let tr = el("tr");
  for (let c of cells) {
    let td = el("td");
    if (c instanceof Node) td.append(c);
    else td.textContent = c;
    tr.append(td);
  }
  id(table).append(tr);
}
async function terms() {
  let a = await api("terms");
  id("termrows").replaceChildren();
  if (!a.length) row("termrows", "暂无术语", "—", "—", "");
  for (let t of a)
    row(
      "termrows",
      t.term,
      direction(t),
      t.preferred,
      btn("删除", async () => {
        await api("terms/" + t.id, null, "DELETE");
        await terms();
      }),
    );
}
id("addterm").onclick = () =>
  run(id("addterm"), async () => {
    await api("terms", {
      src: v("termsrc"),
      dst: v("termdst"),
      term: v("term"),
      preferred: v("preferred"),
    });
    id("term").value = id("preferred").value = "";
    await terms();
  });
async function history() {
  const h = id("history");
  h.replaceChildren();
  let list = await api("history");
  if (!list.length) h.append(el("p", "暂无翻译记录。"));
  for (let t of list) {
    let item = el("article", "", "historyitem");
    item.append(
      btn("删除记录", async () => {
        await api("history/" + t.id, null, "DELETE");
        await history();
      }),
      el(
        "b",
        date(t.created) +
          " · " +
          direction(t) +
          " · " +
          t.kind +
          " · " +
          t.cost +
          " 点",
      ),
      el("p", t.original + "\n" + t.translated),
      el("span", t.engine + "  " + t.issues),
    );
    h.append(item);
  }
}
const statusLabel = {
  paid: "已模拟支付",
  pending: "待支付",
  cancelled: "已取消",
};
function details(o) {
  show(
    "detail",
    "订单详情 · 本地模拟\n" +
      o.id +
      "\n" +
      o.plan +
      " · " +
      o.credits +
      " 点\n模拟金额 ¥" +
      o.price +
      "\n创建于 " +
      date(o.created) +
      "\n" +
      statusLabel[o.status] +
      (o.paid ? "\n支付于 " + date(o.paid) : ""),
  );
  id("dialog").showModal();
}
id("close").onclick = () => id("dialog").close();
async function billing() {
  const b = await api("billing");
  account(b.wallet);
  show("balance", b.wallet.balance + " 点");
  const w = b.wallet;
  id("balance").append(
    el(
      "small",
      "　" + w.plan + (w.expires ? " · " + date(w.expires) + " 到期" : ""),
    ),
  );
  for (let k of ["orders", "changes", "plans"]) id(k).replaceChildren();
  b.plans.forEach((p, i) => {
    let pane = el("div", "", "plan"),
      data = el("div");
    data.append(
      el("b", p.name + " · ¥" + p.price),
      el("small", p.days + " 天　" + p.credits + " 点"),
    );
    pane.append(
      data,
      btn(
        "模拟下单",
        async () => {
          let o = await api("orders/" + i, {});
          await billing();
          details(o);
        },
        "primary",
      ),
    );
    id("plans").append(pane);
  });
  for (let t of b.changes)
    id("changes").append(
      el(
        "div",
        (t.amount > 0 ? "+" : "") +
          t.amount +
          " 点　" +
          t.note +
          "　" +
          date(t.created),
        t.amount > 0 ? "positive" : "negative",
      ),
    );
  if (!b.orders.length) row("orders", "暂无订单", "—", "—", "—", "—");
  for (let o of b.orders) {
    let ops = el("div");
    ops.append(btn("详情", () => details(o)));
    if (o.status === "pending")
      for (let [method, label] of [
        ["simulate", "模拟支付"],
        ["cancel", "取消"],
      ])
        ops.append(
          btn(label, async () => {
            let updated = await api("orders/" + o.id + "/" + method, {});
            await billing();
            toast(statusLabel[updated.status]);
          }),
        );
    row("orders", o.id, o.plan, "¥" + o.price, statusLabel[o.status], ops);
  }
}
settings().catch((e) => toast(e.message));
