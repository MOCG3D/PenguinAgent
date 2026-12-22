# GitFast —— Git 快提交系统

> 终端图形化的 Git / GitHub 管理工具。全中文界面、零第三方依赖（Python 3.8+ 标准库）、
> 内置提交安全审查门与本地加密私密变量库。

![平台](https://img.shields.io/badge/平台-Linux%20%2F%20macOS%20%2F%20WSL%20%2F%20Termux-informational)
![依赖](https://img.shields.io/badge/依赖-零第三方-success)
![许可](https://img.shields.io/badge/许可-AGPL%20v3-blue)

## 快速开始

```bash
# 直接运行（在任意 git 仓库内）
python3 gitfast.py

# 或指定仓库路径
python3 gitfast.py /path/to/repo
```

需要终端支持 curses（Linux / macOS / WSL / Termux 均可；Windows 建议在 WSL 中使用）。

## 功能总览

| 分类 | 功能 |
|------|------|
| 仓库状态 | 分支、最近提交、变更清单（按 修改/新增/删除/未跟踪 分组） |
| 暂存与提交 | 文件勾选式暂存、全选/反选、提交信息输入 |
| **安全审查门** | 提交前强制扫描私密数据与测试数据；检出私密数据即中止，强制提交需**连续三次确认** |
| 拉取 / 推送 | pull（rebase/merge）、push、fetch、远端查看 |
| **镜像加速** | 自动测速选择直连或镜像前缀（gh-proxy.com 等），clone/pull 全部可用；也可手动切换 |
| 分支管理 | 切换 / 新建 / 删除 |
| 日志与差异 | 最近提交、工作区 diff、暂存区 diff、单次提交详情 |
| 克隆仓库 | 粘贴 URL 自动走最快源，指定存放目录，克隆后自动切换工作仓库 |
| 批量更新 | 自动发现当前目录下的本地仓库并逐个 pull |
| **GitHub PR** | 列表 / 详情（含变更统计）/ 创建 / 关闭 |
| **GitHub 议题** | 列表 / 详情含评论 / 创建 / 评论 |
| **私密变量库** | 本地加密存储 Token / 密钥（PBKDF2 + 流密码 + HMAC，权限 0600），增删改查 |
| **GitHub Token 管理流** | 添加 Token 时**联网核验并显示账号信息**（用户名/ID/类型/scopes/限流余量）→ 二次确认 → 加密入库；每次远端操作前重新核验并显示"将以谁的身份执行" |
| **密钥审查联动** | 已入库密钥自动成为提交安全审查的动态规则：待提交内容若包含自己的密钥会被检出中止，杜绝"把自己的 key 提交出去" |
| 多仓库 | 随时切换工作仓库 |

## 安全审查说明

提交前自动扫描待提交文件，规则全部为**通用模式**，不包含任何真实凭据样例：

- 私密数据（检出即中止）：GitHub Token、OpenAI 风格密钥、AWS Key、Slack Token、
  Bearer 凭证、通用 `password/secret/token/api_key = "..."` 赋值、私钥文件内容、JWT、
  带密码的数据库连接串、AppID+Secret 成对出现、手机号、身份证号、邮箱等；
- 测试/调试数据（提示建议清理）：TODO/FIXME、占位符（your-api-key / placeholder 等）、
  明显测试值、调试输出残留；
- 自动忽略：lock 文件、二进制、字体、压缩包等（避免误报与性能损耗）；
- 强制提交：检测到私密数据后可在同一流程内**连续三次确认**强行提交，
  任何一次取消即中止——防止手滑泄露。

## 私密变量库

- 存储位置：`~/.gitfast/secrets.bin`（权限 0600）
- 加密：PBKDF2-SHA256（12 万轮）派生密钥 + SHA-256 计数器流密码 + HMAC 完整性校验
- 主密码不落盘；忘记密码只能删除重建（`rm ~/.gitfast/secrets.bin`）
- 典型用法：添加 `GITHUB_TOKEN` 变量后，PR / 议题功能自动读取

## 镜像加速

内置前缀镜像（按连通性自动测速择优，也可手动切换）：

```
https://gh-proxy.com/        https://ghfast.top/
https://ghproxy.net/         https://mirror.ghproxy.com/
https://gh.llkk.cc/
```

用法为「镜像前缀 + 完整 GitHub URL」，clone / release / raw / archive 均支持；
不支持 SSH 方式克隆（请使用 HTTPS 地址）。

## 键位

| 按键 | 作用 |
|------|------|
| `↑` / `↓` 或 `k` / `j` | 移动选择 |
| `Enter` | 确认 / 切换勾选 |
| `1`–`9` | 数字直达菜单项 |
| `q` / `Esc` | 返回上级 / 取消 |

## 常见问题

- **克隆很慢或失败？** 主菜单「拉取/推送」里选「自动测速选择加速源」，或手动切换镜像后重试。
- **PR/议题提示没有 Token？** 先在「私密变量库」创建库并添加 `GITHUB_TOKEN`
  （需要 `repo` 权限的 Personal Access Token）。
- **扫描误报？** 通用正则难免，可在提交流程中查看命中的具体行后自行判断；
  密码允许你三次确认后强制提交，但请三思。
