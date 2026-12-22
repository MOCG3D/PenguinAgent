---
name: huhobot-qq-api
title: QQ 机器人官方 API v2 规则速查
description: QQ 官方机器人 api-v2 全部硬性限制：频控、额度、被动/主动消息、撤回、错误码、Markdown、素材，均按官方文档与变更记录校准（2026-12）。写任何 QQ 收发代码前先读。
aliases: [QQ API, 频控, 额度, 消息限制]
---

# QQ 机器人官方 API v2 规则速查（2026-12 校准）

来源：bot.q.qq.com/wiki/develop/api-v2（概述页 + autogen 接口页 + 变更记录页）。
**以下全部为硬性限制，工程实现不得自行放宽。**

## 鉴权

- Access Token 默认 7200 秒生命周期，过期必须自行刷新；有效期内重复获取返回同一值；
  **临期前 60 秒内再次获取得到新 token，旧 token 在这 60 秒内仍有效**——可用于提前续期。
- 请求头：`Authorization: QQBot {ACCESS_TOKEN}`，另带 `X-Union-Appid`。
- 限制/额度/频控/配置全部按 APPID 独立计算；不同 AppID 的 user_openid/group_openid/member_openid
  互不通用，不可跨 AppID 复用。`union_group_openid` 是跨应用关联标识，勿与普通 group_openid 混用。

## 消息类型（msg_type）

| 值 | 类型 | 内容字段 | 备注 |
|---|---|---|---|
| 0 | 纯文本 | content | |
| 2 | Markdown | markdown | **content/ark 必须为空**，否则按纯文本处理且 keyboard 丢失 |
| 7 | 富媒体 | media | 需先上传拿 file_info |
| 8 | 图文卡片 | card | 群/单聊 |

- 单聊、群聊自定义 Markdown 已对所有机器人开放（无需申请模板）；频道场景仍需内邀。
- Markdown 图片：公网 URL 或素材管理 `qqbot-media://{file_info}` 引用；单机器人上限 100 张，滑动过期 90 天。
- @用户（新格式，旧 `<@id>` 弃用中）：`<qqbot-at-user id="{member_openid}" />`，群场景必须用 member_openid。
- @全体：`<qqbot-at-everyone />`，要求机器人为群管理员且获群主授权，**每群每个自然日 1 次**，仅文本和 Markdown。

## 被动消息（不消耗主动额度，永远优先）

| 场景 | 有效期 | 每条消息回复上限 |
|---|---|---|
| 单聊 | 60 分钟 | 4 次 |
| 群聊 | 60 分钟 | 5 次；**机器人开发者（账号管理员）本人在群内是群主/管理员时 50 次** |
| 频道 | 5 分钟 | — |

- 50 次的判定是"开发者的 QQ 号在群里的角色"，**不是机器人自身是不是管理员**。
- 群消息的 msg_id 可用于单聊私聊回复（要求好友关系），与群内回复**共用**次数上限。
- 同一 msg_id 多次回复靠**递增 msg_seq**（不填默认 1）；相同 msg_id+msg_seq 重复发送会失败。
- 相同 msg_id 可能多次推送，接收侧要做去重。

## 主动消息额度（平台无余额查询接口，必须本地推算）

| 场景 | 认证 | 未认证 | 单关系(每群/每用户) | 每日上限 |
|---|---|---|---|---|
| 群聊 | 60 条/分钟 | 30 条/分钟 | 20 条/分钟 | 1000 条/群 |
| 单聊 | 10 QPS | 5 QPS 且 30 条/分钟 | 20 条/分钟 | 1000 条/用户 |

- 用户可在客户端关闭"允许主动发送"，关闭后主动消息一律失败（硬性阻断，独立于额度）。
- 工程实现：按 group_openid/user_openid 维度本地计数、自然日滚动；串行排队；
  相邻主动消息随机延迟；不要 1 秒内并发大量 sendMessage。（本项目实现：OutboundThrottle）

## 撤回

- 机器人可撤回自己的消息；**发送超过 2 分钟不可撤回**（错误码 40064004），不要对超时消息反复调用。
- 群内管理员且获授权可撤回普通成员 2 分钟内的消息（成员消息 ID 取自事件 d.id）。
- 错误码可区分"已撤回"与"被其他成员撤回"。

## 查询接口（群）

| 接口 | 说明 |
|---|---|
| GET /v2/groups/{group_openid}/info | 群基本信息（30 次/秒，含群主 openid） |
| GET /v2/groups/{group_openid}/bot_state | 机器人状态，含 admin_permissions（remove_member / recall_others_message / at_all_members） |
| GET /v2/groups/{group_openid}/announces | **群公告列表**（20261211 新增），cursor+limit 游标分页，limit≤50 |
| GET /v2/users/{user_openid}/info | 用户基本信息（20261116 新增） |
| POST /v2/groups/{id}/files 或 /v2/users/{id}/files | 素材上传，file_type=1 图，srv_send_msg=false 只上传 |

- 高风险操作（@全体/撤回他人/移除成员）前先查 admin_permissions 校验授权。
- 单聊事件下发含发送者昵称+头像；群聊事件含 member_nickname+头像——优先用事件数据，少发查询。

## 错误码（以官方 err_code 为准，勿按文本猜测）

- **可重试**：50000000~59999999（服务端内部错误，指数退避+抖动，限总次数）；40011027（token 无效，刷新后重试）。
- **不可重试**：40034145（单用户主动每日上限）、40034146（单群主动每日上限）、40064004（撤回超时）、
  msg_id 过期、参数错误、无权限、用户拒收、内容拦截。
- 高频段：400343xx（权限与次数上限/图片转存）、400540xx（禁言/非群成员/无好友/超长/拒收/流式分片）、
  400640xx（撤回时限/操作频繁/已撤回）、4007xxxx（OpenID 无效/主动超额）、4009xxxx（富媒体）、5xxxxxxx（系统异常稍后重试）。
- 写操作失败**不得静默吞错**；"可重试"≠无限重试（平台会对异常调用暂停接口能力）。

## 事件（订阅时注意）

- 20261218 下线：GROUP_MSG_RECEIVE / GROUP_MSG_REJECT → 合并为 **GROUP_BOT_RECV_SCOPE_CHANGE**。
- 20261211 新增 4 类：GROUP_BOT_PROACTIVE_MSG_CHANGE（主动开关变更）、GROUP_BOT_RECV_SCOPE_CHANGE、
  GROUP_MEMBER_ROLE_CHANGE（成员角色变更）、GROUP_BOT_PERMISSION_CHANGE（机器人管理员权限变更）。
- 群消息事件：GROUP_AT_MESSAGE_CREATE（@触发）等；入群须知在公告接口首页最前。

## 官方文档入口

- 概述与限制：bot.q.qq.com/wiki/develop/api-v2/server-inter/message/overview.html
- 群消息发送：.../autogen/api/v2_groups_group_openid_messages.post.html
- 变更记录：.../develop/api-v2/changelog.html （**动手前先看最新变更**）
- Markdown：.../server-inter/message/type/markdown.html
- 素材管理：.../server-inter/message/material-management.html

## 本项目对应实现（写代码前先看现成的）

| 官方规则 | 代码位置（common/Bot/src/main/java/agent/） |
|---|---|
| 被动槽位/递增 seq | messaging/PassiveReplyLedger.java |
| 节流+每日额度+串行 | messaging/OutboundThrottle.java |
| 播报聚合 | messaging/BroadcastAggregator.java |
| 单聊扩展字段 | messaging/C2cMsgData.java |
| 群管理 API | ai/GroupManagementApi.java |
| 工具注册 | ai/AgentTools.java（buildTools） |
| 收发核心 | QClient.java（所有发送必须走它） |
