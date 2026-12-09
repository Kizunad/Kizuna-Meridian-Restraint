# 仓库协作约定

- 本仓负责 Minecraft Java 版 26.2 的囚禁：手铐、脚铐、拴桩，铐的承受上限和生物挣扎。脱困（船、寻路不通、拆方块）在类人仓，不放这里。
- 判断一律按身体：铐不铐得上看有没有对应的肌肉组标签，挣不挣得开看 Framework 算出的组织爆发功率。不按物种、境界名单写死。
- 读身体只走伤害附属给的「已提交身体」读法；挣扎做功走健康宿主的可信做功入口，不绕过 Framework 事务。
- Meridian 各附属按完整装配运行；不得添加缺少必需附属时的替代路径、降级或可选依赖判断。
- 数值在 `meridian-restraint.toml`，拼错、越界拒绝启动。新增一档铐要同时加物品、配方、图标、图鉴条目和双语文字。
- 每 tick 的处理只扫已加载、戴铐或拴着的生物名单，不扫全世界实体；改挣扎节拍或读身体的方式要重跑性能实测（`-PrestraintPerf=1`）。
- 简体中文沟通、文档与函数内意图注释；公开标识符用英文。文档唯一编辑源为 `docs/wiki/`，README 仅作入口。
- 未获授权不提交、推送或远端建仓。许可为 PolyForm Noncommercial 1.0.0，保留第三方许可。

## 构建和测试

构建、测试一律走工作区的 `kz`（`~/Code/Kizuna-remote-session/scripts/kz`），不直接运行 `./gradlew`。细则以 `~/Code/Kizuna-remote-session/handoff/codex-worker-rules.md` 为准，动手前先读。

- 单测、构建和服务端 GameTest：`kz test ~/Code/<本仓的 worktree>`
- 要带上别的仓的 worktree 一起测：每个加一次 `--with ~/Code/<那个仓的 worktree>`
- 客户端测试：`kz client ~/Code/<本仓的 worktree> restraint`
- 性能实测：`kz test ~/Code/<本仓的 worktree> --part gametest -- -PrestraintPerf=1 -PgametestFilter=RestraintPerfGameTest`，结果在运行目录 `perf-restraint.txt`
- 不提交、不推送；在自己的 worktree（`~/Code/wt-*`）里改，不改主目录。
