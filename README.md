# 多来源公开订阅采集与节点整理工具（Fork 维护版）

本 Fork 在上游订阅采集基础上增加了来源诊断、真实代理协议验证，以及自动发布流程。

## 最新验证订阅

**Clash / Mihomo 订阅：**

```text
https://raw.githubusercontent.com/q13476582886-afk/mianfeijiedian/feature/multi-source-reliability/feed/clash-latest.yaml
```

**最近一次质量报告：**

[查看最新节点质量报告](https://github.com/q13476582886-afk/mianfeijiedian/blob/feature/multi-source-reliability/feed/latest-quality-report.md)

**更新时间和运行信息：**

[查看 latest.json](https://raw.githubusercontent.com/q13476582886-afk/mianfeijiedian/feature/multi-source-reliability/feed/latest.json)

目前没有节点通过 V2Ray 格式的独立验证，因此不会发布 V2Ray 订阅文件；自动发布流程会删除不存在或过期的 V2Ray 输出，避免误用旧订阅。

> 当前自动发布工作流已在功能分支完成一次端到端成功运行。定时任务配置为每 6 小时运行一次；GitHub 的 schedule 事件只会在默认分支生效，因此合并到 main 后才会按计划自动更新。功能分支可通过 Actions 手动触发。

## 验证口径

- **来源抓取**：统计订阅列表、有效 URL 和各来源解析结果。
- **TCP 探测**：只说明目标端口可建立 TCP 连接，不代表代理可用。
- **真实代理验证**：通过 Mihomo 启动对应代理协议，并经该代理发起 HTTPS 请求；只有成功完成请求的节点才进入 Clash 发布文件。
- **安全提醒**：公开订阅节点由第三方运营，项目无法验证其运营者身份、日志策略或隐私保护。不要通过不可信节点传输账号密码、个人资料或其他敏感信息。

## 抓取来源

订阅源由 `sub/pool/subs` 维护；动态订阅源列表由 `sub/pool/sublists` 维护。当前在原有来源基础上增加了以下公开上游：

| 上游来源 | 订阅入口 |
|------|------|
| clashfreenode.com | 原有来源 |
| [Barabama/FreeNodes](https://github.com/Barabama/FreeNodes) | merged.txt |
| [learnLi/free-nodes](https://github.com/learnLi/free-nodes) | output branch / list.txt |
| [SoliSpirit/v2ray-configs](https://github.com/SoliSpirit/v2ray-configs) | Subscriptions/Sub2–Sub4.txt |

抓取时会对来源地址去重；单个来源超时、失效或格式不兼容不会中断其他来源。来源 URL 的查询参数不会写入报告，以免意外泄露订阅令牌。

## 自动化与诊断

- [自动更新与发布工作流](https://github.com/q13476582886-afk/mianfeijiedian/actions/workflows/auto-publish-subscriptions.yml)
- [实时节点质量诊断工作流](https://github.com/q13476582886-afk/mianfeijiedian/actions/workflows/subscription-integration.yml)
- [所有 Actions 运行记录](https://github.com/q13476582886-afk/mianfeijiedian/actions)

自动发布前会执行来源抓取、节点解析、Mihomo 协议连接和 HTTPS 请求验证。若没有节点通过验证，发布检查会失败，不会用未验证节点覆盖有效订阅。

## 客户端下载

| 名称 | 操作系统 | 地址 |
|------|----------|------|
| FlClash | Mac/Linux/Windows/Android | [GitHub](https://github.com/chen08209/FlClash) |
| Clash Verge | Mac/Linux/Windows | [GitHub](https://github.com/clash-verge-rev/clash-verge-rev) |
| Clash Meta Android | Android | [GitHub](https://github.com/MetaCubeX/ClashMetaForAndroid) |
| ClashX Meta | Mac | [GitHub](https://github.com/MetaCubeX/ClashX.Meta) |
| V2RayN | Windows | [GitHub](https://github.com/2dust/v2rayN) |
| V2RayNG | Android | [GitHub](https://github.com/2dust/v2rayNG) |
| V2RayU | Mac | [GitHub](https://github.com/yanue/V2rayU) |

## 节点状态网站

静态入口在 `web/index.html`。本地可在仓库根目录执行 `python -m http.server 8000 --directory web`。页面查询功能分支的发布元数据，以同一提交读取报告和文件清单。超过两个检测周期（12 小时）隐藏订阅入口。发布工作流历史独立读取，网络或 GitHub API 限流会显示读取失败。

在仓库 Settings → Pages 选择 GitHub Actions 并允许网站分支部署后，网站工作流可部署静态文件。订阅检测由独立工作流负责，定时触发需要该工作流位于默认分支。第三方代理的隐私和长期可用性无法保证。
