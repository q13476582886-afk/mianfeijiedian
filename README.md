# 爬虫自动抓取免费的clash/v2ray节点订阅，每天自动更新。

🕙更新时间：2026年11月29日 10:36:01

## 免费节点订阅链接

v2ray订阅链接：

```
https://raw.githubusercontent.com/danmaifu/mianfeijiedian/main/feed/v2ray-20261129.txt
```

clash订阅链接：

```
https://raw.githubusercontent.com/danmaifu/mianfeijiedian/main/feed/clash-20261129.yaml
```
## 抓取来源

订阅源由 `sub/pool/subs` 维护；动态订阅源列表由 `sub/pool/sublists` 维护。当前在原有来源基础上增加了以下公开上游：

| 上游来源 | 订阅入口 |
|------|------|
| clashfreenode.com | 原有来源 |
| [Barabama/FreeNodes](https://github.com/Barabama/FreeNodes) | merged.txt |
| [learnLi/free-nodes](https://github.com/learnLi/free-nodes) | Releases / list.txt |
| [SoliSpirit/v2ray-configs](https://github.com/SoliSpirit/v2ray-configs) | Subscriptions/Sub2–Sub4.txt |

抓取时会对来源地址去重；单个来源超时、失效或格式不兼容不会中断其他来源。每次抓取后，`sub/info.md` 会记录各来源解析出的节点数、耗时和结果。来源 URL 的查询参数不会写入报告，以免意外泄露订阅令牌。

**注意：** 这些均为第三方公开发布的订阅数据，节点运营者身份和隐私做法无法由本项目验证。TCP 连通或测速通过也不代表节点可信或长期稳定；不要用来传输敏感信息。

## 客户端下载

| 名称 | 操作系统 | 地址 |
|------|----------|------|
| FlClash | Mac/Linux/Windows/Android | [https://github.com/chen08209/FlClash](https://github.com/chen08209/FlClash) |
| Clash Verge | Mac/Linux/Windows | [https://github.com/clash-verge-rev/clash-verge-rev](https://github.com/clash-verge-rev/clash-verge-rev) |
| Clash Meta Android | Android | [https://github.com/MetaCubeX/ClashMetaForAndroid](https://github.com/MetaCubeX/ClashMetaForAndroid) |
| ClashX Meta | Mac | [https://github.com/MetaCubeX/ClashX.Meta](https://github.com/MetaCubeX/ClashX.Meta) |
| V2RayN | Windows | [https://github.com/2dust/v2rayN](https://github.com/2dust/v2rayN) |
| V2RayNG | Android | [https://github.com/2dust/v2rayNG](https://github.com/2dust/v2rayNG) |
| V2RayU | Mac | [https://github.com/yanue/V2rayU](https://github.com/yanue/V2rayU) |