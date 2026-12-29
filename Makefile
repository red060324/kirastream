.PHONY: task-start branch-check branch-clean release-check test-lifecycle agent-check test-agent-check help infra-up infra-down test-go bench-go vet-go test-ts typecheck compliance-scan test-quick pre-merge sync-icons

help: ## 显示所有可用的工程与门禁命令
	@grep -E '^[a-zA-Z_-]+:.*?## .*$$' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*?## "}; {printf "\033[36m%-20s\033[0m %s\n", $$1, $$2}'

infra-up: ## 启动本地 PostgreSQL (pgvector) 与 Redis 容器
	docker compose -f deploy/docker-compose.yml up -d

infra-down: ## 停止本地基础设施容器
	docker compose -f deploy/docker-compose.yml down

vet-go: ## 运行 Go 静态检查
	cd services/api && go vet ./...

ifeq ($(shell uname -s),Darwin)
GO_LDFLAGS := -ldflags="-linkmode=external"
else
GO_LDFLAGS :=
endif

test-go: ## 运行 Go 单元测试（开启竞态检测 -race）
	cd services/api && go test -race $(GO_LDFLAGS) -count=1 ./...

bench-go: ## 运行 Go 核心模块基准压测
	cd services/api && go test $(GO_LDFLAGS) -run='^$$' -bench=. -benchmem ./...

typecheck: ## 运行前端与 Electron 主进程 TypeScript 类型检查
	npm run typecheck

test-ts: ## 运行前端与客户端单元测试
	npm run test

compliance-scan: ## 扫描生产路径临时测试残留、禁用注解与安全红线
	bash .agents/skills/kirastream-test-guard/scripts/compliance_scan.sh

test-quick: vet-go test-go typecheck ## 快速增量自检（日常提交前）

pre-merge: compliance-scan vet-go test-go typecheck test-ts ## PRE_MERGE 全量合入门禁
	@echo "✅ All PRE_MERGE verification gates passed."

sync-icons: ## 从单一矢量母版一键同步全平台（Android/Desktop/Admin/iOS/Web）应用图标
	@python3 -B packages/brand/sync_brand_icons.py

agent-check: ## 查看当前分支的 Spec 状态与下一步
	@python3 -B "$(dir $(firstword $(MAKEFILE_LIST))).agents/scripts/agent_check.py"

.PHONY: project-status parallel-check test-project-status
project-status: ## 只读汇总登记工作区、主干活动需求与 PR（OFFLINE=1 仅本地）
	@python3 -IB "$(dir $(firstword $(MAKEFILE_LIST))).agents/scripts/project_status.py" status

parallel-check: ## 只读对照主干与并行任务的路径、规则和共享依赖
	@python3 -IB "$(dir $(firstword $(MAKEFILE_LIST))).agents/scripts/project_status.py" parallel

test-project-status: ## 在临时仓及离线响应中验证工作区查询
	@python3 -B -m unittest discover -s .agents/scripts -p 'test_project*.py'

test-agent-check: ## 在独立 Git 仓库中验证通用检查和 Hook
	@python3 -B .agents/scripts/test_agent_check.py
	@python3 -B .agents/scripts/test_spec_flow.py
	@python3 -B .agents/scripts/test_spec_rules.py
	@python3 -B .agents/scripts/test_spec_archive.py
	@python3 -B -m unittest discover -s .agents/scripts -p 'test_spec_verify*.py'
	@python3 -B .agents/scripts/test_research.py
	@python3 -B .agents/scripts/test_scope.py

.PHONY: spec-check spec-diff spec-archive spec-rules spec-rollback-preview research-check spec-review-check
spec-rules: ## 定位能力规则和来源，可指定 DOMAIN 或 RULE
	@python3 -B .agents/scripts/spec_flow.py rules

spec-rollback-preview: ## 只读预览能力规则回退条件
	@python3 -B .agents/scripts/spec_flow.py rollback

research-check: ## 只读核对指定 CHANGE 的证据、引用和结论
	@python3 -B "$(dir $(firstword $(MAKEFILE_LIST))).agents/scripts/spec_flow.py" research

spec-review-check: ## 严格核对独立评审，STAGE=research 或 scope 可在正式方案前运行
	@python3 -B "$(dir $(firstword $(MAKEFILE_LIST))).agents/scripts/spec_flow.py" review

spec-check: ## 按当前分支或 CHANGE 检查需求、场景、任务和验收结果
	@python3 -B .agents/scripts/spec_flow.py check

spec-diff: ## 查看指定 CHANGE 与能力基线的差异
	@python3 -B .agents/scripts/spec_flow.py diff

spec-archive: ## 预览归档，仅 APPLY=1 EXPECT=指纹 时写入
	@python3 -B .agents/scripts/spec_flow.py archive

task-start: ## 刷新主干、自动清理已合入的空闲本地任务分支并创建新分支（指定 BRANCH=feat/example）
	@python3 -B "$(dir $(firstword $(MAKEFILE_LIST))).agents/scripts/branches.py" start

branch-check: ## 刷新远端引用并核对本地分支与 PR
	@python3 -B "$(dir $(firstword $(MAKEFILE_LIST))).agents/scripts/branches.py"

branch-clean: ## 默认预览，指定 BRANCH、TIP 和 APPLY=1 执行
	@python3 -B "$(dir $(firstword $(MAKEFILE_LIST))).agents/scripts/branches.py" $(if $(filter 1,$(APPLY)),--apply) $(if $(filter 1,$(WORKTREE)),--worktree)

release-check: ## 只读核验最新正式 APK、校验和、签名与线上 OTA
	@python3 -B .agents/scripts/release.py check

test-lifecycle: test-delivery ## 在临时仓库回归分支清理、发版、多端预检、CI 拆端、OTA、API 与 Admin 恢复
	@python3 -B .agents/scripts/test_lifecycle.py
	@python3 -B .agents/scripts/test_platform_release.py
	@python3 -B -m unittest discover -s .agents/scripts -p 'test_ci*.py'
	@python3 -B -m unittest discover -s .agents/scripts -p 'test_ota*.py'
	@python3 -B .agents/scripts/test_api_recovery.py
	@python3 -B .agents/scripts/test_local_branch_cleanup.py
	@python3 -B .agents/scripts/test_admin_recovery.py

.PHONY: test-delivery
test-delivery: ## 在临时 Git 仓库及模拟 API 上验证无人值守交付
	@python3 -B -m unittest discover -s .agents/scripts -p 'test_delivery*.py'

.PHONY: delivery-check
delivery-check: ## 只读核对 GitHub 交付环境及主干保护
	@python3 -B .agents/scripts/delivery_check.py
