# 范围与交付物

- [x] [PRE_MERGE] T-1 AC-1 迁移 `packages/brand/sync_brand_icons.py` 桌面品牌图标输出至 `packages/brand/exports/desktop/{icon.png,icon.icns,icon.ico}` 并更新 `packages/brand/README.md`，实跑确认不再创建 `apps/desktop/`
- [x] [PRE_MERGE] T-2 AC-1 删除 `apps/desktop/` 目录，更新根 `package.json` 描述、`package-lock.json` 工作区锁文件、`README.md` 与 `ARCHITECTURE.md`（保留 `packages/shared-types`、`apps/admin` 与 `.agents/scripts/android_notes.py` 历史路径兼容）
- [x] [PRE_MERGE] T-3 AC-1 运行全量验证门禁（`make pre-merge`、`npm run build --workspace=@kirastream/admin`、`make test-agent-check`、`make test-lifecycle`、`make sync-brand-icons` 复核及 `apps/android` 构建核验）并记录实测结果
