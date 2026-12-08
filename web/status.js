const repo = "q13476582886-afk/mianfeijiedian";
const branch = "feature/multi-source-reliability";
const api = "https://api.github.com/repos/" + repo;
const byId = id => document.getElementById(id);
async function get(url, json = true) {
  const response = await fetch(url);
  if (!response.ok) throw Error(String(response.status));
  return json ? response.json() : response.text();
}
function link(label, url) {
  const a = document.createElement("a");
  a.textContent = label;
  a.href = url;
  return a;
}
const runs = get(api + "/actions/workflows/auto-publish-subscriptions.yml/runs?per_page=8&branch=" + branch);
async function publication() {
  const commits = await get(api + "/commits?path=feed/latest.json&per_page=1&sha=" + branch);
  const sha = commits[0]?.sha;
  if (!/^[a-f0-9]{40}$/.test(sha)) throw Error("缺少发布提交");
  const raw = "https://raw.githubusercontent.com/" + repo + "/" + sha + "/feed/";
  const [meta, report, files] = await Promise.all([
    get(raw + "latest.json"), get(raw + "latest-quality-report.md", false),
    get(api + "/contents/feed?ref=" + sha)
  ]);
  const date = new Date(meta.updated_at_utc);
  if (!Number.isFinite(date.getTime())) throw Error("缺少有效发布时间");
  const fields = [["检测来源","Subscription sources checked"],["解析成功来源","Sources yielding nodes"],["去重节点","Unique parsed nodes"],["TCP 通过 / 抽样","TCP sample"],["HTTPS 严格通过","Mihomo protocol + HTTPS verified"]];
  const values = fields.map(([, key]) => report.split(/\r?\n/).find(line => line.startsWith("- " + key + ": "))?.split(": ")[1]);
  const count = Number(values.at(-1));
  const stale = Date.now() - date.getTime() > 12 * 3600000;
  byId("state").textContent = (stale ? "发布已过期" : count > 0 ? "最近发布验证通过" : "缺少通过记录") + " · " + date.toLocaleString("zh-CN");
  fields.forEach(([label], i) => {
    const group = document.createElement("div");
    const term = document.createElement("dt"), value = document.createElement("dd");
    term.textContent = label;
    value.textContent = /^[\d /]+$/.test(values[i]) ? values[i] : "未报告";
    group.append(term,value);
    byId("metrics").append(group);
  });
  byId("report").append(link("查看本次质量报告",raw + "latest-quality-report.md"));
  const latestRun = (await runs.catch(() => null))?.workflow_runs?.[0];
  const current = latestRun?.conclusion === "success" && String(latestRun.id) === String(meta.run_id);
  if (!current) byId("state").textContent += " · 尚未确认最近一轮成功发布";
  if (!current || stale || !(count > 0)) {
    byId("links").textContent = "当前没有可确认有效的订阅。";
    return;
  }
  for (const [label,file] of [["Clash / Mihomo","clash-latest.yaml"],["V2Ray / Xray","v2ray-latest.txt"]]) {
    if (!files.some(entry => entry.name === file && entry.size > 0)) continue;
    const url = raw.replace(sha,branch) + file;
    const row = document.createElement("p"), button = document.createElement("button");
    button.textContent = "复制订阅地址";
    button.onclick = async () => {
      try { await navigator.clipboard.writeText(url); button.textContent = "已复制"; }
      catch { button.textContent = "请右键订阅链接复制地址"; }
    };
    row.append(link(label,url),button);
    byId("links").append(row);
  }
}
async function history() {
  const data = await runs;
  for (const run of data.workflow_runs) {
    const item = document.createElement("li");
    item.append(link("#" + run.run_number + " · " + (run.conclusion || run.status) + " · " + new Date(run.created_at).toLocaleString("zh-CN"),run.html_url));
    byId("history").append(item);
  }
  if (!data.workflow_runs.length) byId("history").textContent = "暂无运行记录";
}
publication().catch(() => { byId("state").textContent = "读取失败，请稍后刷新"; });
history().catch(() => { byId("history").textContent = "暂时无法读取工作流记录"; });
