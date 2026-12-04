# `store/` — HoloVoice XR 商店合规与素材字段 / Store Compliance & Asset Fields

本目录是分区 D（文档、合规文案与对外素材）的交付物，集中存放 PICO 商店上架所需的双语字段草案、隐私政策托管说明与素材清单。所有文案为公开可发布内容，不得包含设备序列号、私网地址、令牌、内部主机名或任何第三方消息内容。

This directory holds partition D deliverables: bilingual PICO store listing drafts, privacy-policy hosting guidance and the visual-asset manifest. Everything here is public-release material and must stay free of serial numbers, private addresses, tokens, internal hostnames and third-party message content.

## 文件 / Files

| 文件 | 内容 | 状态 |
| --- | --- | --- |
| [`listing.zh-CN.md`](./listing.zh-CN.md) | PICO 国区商店字段草案（名称、副标题、短/长描述、关键词、权限与数据声明、版本说明、素材要求） | 草案，待运营主体替换 `【…】` 占位符并合规审阅 |
| [`listing.en.md`](./listing.en.md) | English store listing draft with the same field keys | Draft; replace placeholders before submission |
| [`PRIVACY_HOSTING.md`](./PRIVACY_HOSTING.md) | 隐私政策定稿、托管与 URL 回填步骤 | 可执行；托管为用户/运营本人操作 |
| [`ASSET_MANIFEST.md`](./ASSET_MANIFEST.md) | 6 张 2560×1440 详情图 + 4 类截图的清单、规格、拍摄与校验流程（T08） | 清单与校验器已提交；2 张当前浅色图 ready，其余真机图片随 T06 窗口拍摄，标注「真机待验」 |
| [`validate_store.py`](./validate_store.py) | 商店字段双语键校验、隐私政策章节/主题校验、素材尺寸数量校验、严格 Markdown 链接校验 | 随任务提交，配 `test_validate_store.py` 单测 |

隐私政策正文位于 [`../docs/PRIVACY.md`](../docs/PRIVACY.md)（中英双语）。

## 校验 / Validation

```bash
# 从仓库根目录运行：双语键一致性、隐私政策必备主题、素材清单结构与 ready 素材尺寸
python3 store/validate_store.py

# T06 素材全部就位后：要求 manifest 中 pending 素材也存在且尺寸精确
python3 store/validate_store.py --strict

# 额外的严格 Markdown 链接检查（含嵌套徽章外层链接、跳过代码块），T28 起纳入
python3 store/validate_store.py --links

# 校验器自身的单元测试（临时目录与合成 PNG，无第三方依赖）
python3 -m unittest store.test_validate_store -v
```

仓库 CI 的文档门禁是 `.github/workflows/ci.yml` 中的 docs audit（`make audit` + 内置 Markdown 链接/脱敏检查）；`validate_store.py` 是分区 D 的额外验收脚本，覆盖 CI 正则漏掉的嵌套徽章链接与商店字段键。

## 提交前清单 / Before submission

1. 替换两份 listing 与 `docs/PRIVACY.md` 中的全部 `【…】` 占位符（主体、邮箱、隐私 URL、生效日期）。
2. 运营/合规审阅隐私政策与商店描述；托管隐私政策并回填 URL（见 [`PRIVACY_HOSTING.md`](./PRIVACY_HOSTING.md)）。
3. 按 `ASSET_MANIFEST.md` 在 T06 真机窗口拍摄 6 张详情图与 4 类截图，运行 `python3 store/validate_store.py --strict` 全部通过。
4. 运行 `make audit` 与 CI 文档审计；确认 README 所有链接有效。
5. 商店提交、账号与签名等外部操作由运营主体/用户本人完成；本目录只提供草稿与校验工具。
