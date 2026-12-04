# 隐私政策托管说明 / Privacy Policy Hosting Guide

T07 交付的隐私政策正文在 [`../docs/PRIVACY.md`](../docs/PRIVACY.md)，为中英双语草案，含 `【…】` 占位符。PICO 国区审核要求提供可公开访问的隐私政策 URL（无需登录、移动端可打开）。本文件说明定稿与托管步骤；所有外部账户与域名操作由运营主体本人执行。

The privacy policy source is the bilingual draft at [`../docs/PRIVACY.md`](../docs/PRIVACY.md) with `【…】` placeholders. PICO store review requires a publicly reachable privacy-policy URL (no login, mobile-readable). This guide covers finalization and hosting; domain and account actions are performed by the operator.

## 1. 定稿前必须替换的占位符 / Placeholders to replace

| 占位符 | 说明 |
| --- | --- |
| `【运营主体法定名称…】` / `[Legal entity name…]` | 与 PICO 开发者账号主体、商店上架主体一致；如审核要求，补充法定地址 |
| `【privacy@your-domain…】` / `[privacy@your-domain…]` | 真实可收信的隐私联系邮箱（建议使用自有域名邮箱或专用邮箱） |
| `【https://your-domain/privacy…】` / `[https://your-domain/privacy…]` | 托管后的最终 URL；生效日期填写实际发布日期 |

同时请运营/合规审阅：数据类别描述是否与实际上架版本一致、云服务商链接是否为最新、模型许可地域限制表述是否准确。

## 2. 托管方式（任选其一）/ Hosting options

1. **GitHub Pages（与开源仓库同源，最快）**：把定稿后的 `docs/PRIVACY.md` 作为公开仓库页面发布（例如仓库 Settings → Pages，或使用 `docs/` 目录 + Jekyll）。Markdown 可直接渲染；如需更稳定的排版，可用仓库已有的静态站点或任意 Markdown 渲染器导出为单页 HTML。
2. **自有域名静态托管**：把中英双语内容发布到自有站点的 `/privacy` 路径（或 `/privacy/zh` 与 `/privacy/en` 两个页面并互相链接），使用 HTTPS。
3. **商店/开发者平台提供的隐私政策托管字段**：若 PICO 开发者后台提供隐私政策托管或表单，按其要求粘贴定稿文本。

托管页面不得包含：设备序列号、局域网 IP、配对码、令牌、内部主机名、任何飞书/Lark 内容或个人信息。发布前运行 `make audit` 与 `python3 store/validate_store.py`。

## 3. 托管后回填 / Wire the URL back

1. 把最终 URL 填入 [`listing.zh-CN.md`](./listing.zh-CN.md) 与 [`listing.en.md`](./listing.en.md) 的 `privacy_url` 字段（替换反引号中的占位值）。
2. 更新 [`../README.md`](../README.md) 的 Privacy / 隐私政策章节链接。
3. 在 PICO 开发者后台的隐私政策 URL 字段填写同一地址。
4. 用手机（未登录任何内部账号的浏览器）打开 URL，确认中英文均可读、链接可跳转。

## 4. 版本维护 / Maintenance

隐私政策内容随数据流向变化（例如 T23 应用内模型下载、T25 字幕注入接口、新云服务商）时，先更新 `docs/PRIVACY.md` 并重新发布；商店版本说明中提示重大变更。仓库中的草案与托管页面应保持同版；建议在政策页标注版本号与生效日期。
