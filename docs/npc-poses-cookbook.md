# 生人活计与手势接线手册

给剧情里的一个人指定平和站姿、加专门活计（站着、坐着做的事）或一次性手势，照下面填空。PA-Mobs 的 Java 一行都不用改：名字写在实体标签里，剪辑进 PA 的索引，时长从索引读。行为细节见 [design.md「日常姿态」](design.md#日常姿态)。

## 0. 环境

- 用 MotionBricks 生成、导入剪辑的脚本（`author_*_pa.py`、`import_*_pa.py`，包括傀儡的 `author_golem_pa.py`、`import_golem_pa.py`）一律用 `~/Code/MotionBricks-Intergrate-Test/.venv/bin/python` 跑，不用系统 `python3`。原因：导入链会走到 MotionBricks 仓 `scripts/` 下的 `author_piglin_sword_pa.py` 这类共用脚本，它们 `import onnxruntime`，系统 Python 没装；直接用系统 Python 会在 import 时报 `ModuleNotFoundError: onnxruntime`。
- 长时间的生成、导入走 `kz-bg`：`~/Code/Kizuna-remote-session/scripts/kz-bg -- ~/Code/MotionBricks-Intergrate-Test/.venv/bin/python <脚本> … > log 2>&1 &`。
- 只用标准库的检查脚本（本仓 `scripts/check_mob_clipping.py`、`scripts/test_mob_geometry.py`，PA 的 `analyze_animation.py`）系统 `python3` 就能跑，Gradle 任务也是这么调的。

## 1. 起名

- 活计名、手势名用小写加下划线，带上自己的前缀：剧情人物用人物或场景名（`seer_`、`chenke_`、`rumor_`），外部贡献者用 `<贡献者>_`（如 `meiwang_`）。名字就是剪辑 ID 的一部分，起了就别改（存档里的标签会留着它）。
- 活计不能叫 `sleeves`、`talk`（本附属自己的标签），也不能叫 `akimbo`、`arms_crossed`、`hands_behind`（旧站姿名，现在当平和姿态用）。

## 2. 剪辑（PA 仓）

按 PA 的动作验收规矩做（`docs/animation-acceptance.md`），进 PA 的 `player_anim_index.json`：

| 用途 | 剪辑 ID | 说明 |
|---|---|---|
| 活计进入 | `idle_<名>_enter` | 一次性，`hold_on_last_frame`。可以没有（直接进循环）。坐着的活计就是坐下段。 |
| 活计循环 | `idle_<名>` | 循环。必须有，没有就不摆。 |
| 活计退出 | `idle_<名>_exit` | 一次性。可以没有（直接停下）。坐着的就是起身段。 |
| 挨打快版退出 | `idle_<名>_exit_quick` | 可选。有就挨打那一刻播它，没有就直接停下。 |
| 手势 | `gesture_<名>` | 一次性。站着的手势首尾落在垂手站 `calm_hands_down` 的首帧上（平和待机里先收回垂手站再播）；专给某段活计的手势首尾落在那段活计循环的基准姿势上。 |
| 平和姿态 | `calm_<名>_enter`、`calm_<名>`、`calm_<名>_exit` | 本附属自带垂手站和五种（背手、叉腰、抱臂、扶腰带、拢袖），一般不用另做。要给某个人另做一种站姿才加：进入段从垂手站首帧起，退出段回到它。 |

- 村民、流浪商人（袍子）、女巫、灾厄村民另出一份 `_robed`；换了玩家骨架的（打了 `skeleton.player`）和别的生物用不带后缀的玩家版。只给一种骨架演的就只出那一种。
- 活计的进入段从垂手站 `calm_hands_down` 首帧起、退出段回到它（不要再锚在拳架 `stance_idle` 上）。
- 时长不用登记：PA-Mobs 读剪辑的 `animation_length`，按 20 tick/s 向上取整。剪辑改长改短，排段自动跟着变。
- 手里拿着东西的剪辑，索引条目的 `hand` 写对（PA 的规矩），手持物照常显示。

## 3. 打标签（剧情仓）

标签前缀都是 `kizuna_players_animation_mobs.`，剧情仓不必引用 PA-Mobs 的类，直接写字符串（`StoryPoses` 里已有常量）：

| 标签 | 读法 | 效果 |
|---|---|---|
| `calm` | 留着 | 不是村民、流浪商人的人形生物（剧情请来的卫道士这类）也要平和待机。村民、流浪商人不用打。 |
| `calm.<名>` | 留着 | 这个人只摆这几种平和姿态（`hands_down` 只垂手站）；只一种就一直摆。不打的按 UUID 取两种。撤掉它、改打 `idle.<名>`，会马上去摆那段活计。 |
| `idle.<名>` | 留着 | 只摆这几种活计；人站着时打上，收了眼下的姿态马上去摆，不等它到点（指定了 `calm.<名>` 的照旧轮着来）；只一种、又没打 `calm.<名>` 的一直摆，打了的两样轮着来。撤掉就播退出段（村民回平和待机，别的生物播完放手）。 |
| `gesture.<名>` | 读到就移除 | 播一次手势，播完回原来那一段。正在播时再来的按到达顺序排着，不截断；同一 tick 来的按名字排，要分先后就隔一 tick 打。 |
| `grounded` | 留着 | 交谈、交易不退出活计（坐地的人不起身、不收手）。 |
| `work_after_gesture` | 留着 | 站着做完手势直接接着做活计（循环段从头播），不在垂手站歇 6–15 秒。只给手势末帧就是活计循环首帧的人打，不然接缝会跳。 |
| `idle.talk` | 读到就移除 | 交谈：站着的收回垂手站（摆着活计的先退出活计），播一个说话手势，说完回原来的姿态；火边坐着的收手入袖；有 `grounded` 的不动。同一 tick 也打了 `gesture.<名>` 的只播那个手势，不再加说话手势。 |
| `skeleton.player` | 留着 | 改播玩家版（穿专属皮肤的人）。 |
| `idle.campfire`、`idle.sleeves` | 留着 | 本附属自带的火边坐、抱袖。 |

- **自己登记的人形生物**（玩家骨架、不是村民、灾厄村民、女巫、僵尸、骷髅、猪灵这些原版类）默认没人管，打了标签也不读。在自己的数据包里写 `data/kizuna_players_animation_mobs/tags/entity_type/humanoid_skeleton.json`，把实体类型列进 `values`，上面的标签就都认，播不带后缀的玩家版。
- 不在打斗、不在走动的人始终在播平和待机（不露拳架）；进打斗抬拳，脱战 3 秒放拳回垂手站。
- 有活计的演员到场 1 秒就开始摆；有 AI 的人走动、打斗时自动停下，站定先垂手站 3 秒再摆。
- **朝向**：手势期间朝向锁在手势开始那一刻。要先转身再做手势，就在打 `gesture.<名>` 之前（同一 tick 也行）设好朝向；手势播完（`MobIdlePoses.gesturing(entity)` 变回假）后再转回来。
- **挨打**：挨打那一刻收手（站着的抬拳；摆活计的有快版退出段播快版，没有就直接露出拳架）；挨打前排着的手势作废，挨打之后再点的照常播（例如撤掉活计标签、再点 `gesture.<名>` 让他起身溜走）。

## 4. 启动核对

宿主的数据加载器在启动时用 `MobClipIndex.has("<剪辑 ID>")` 核对自己写的每个名字（记得按骨架加不加 `_robed`），缺了就报错。运行时 PA-Mobs 遇到索引里没有的活计不摆、手势跳过，每个名字记一次警告。

## 5. 测试

- 剧情仓的 GameTest 只核对自己写的标签（`idle.<名>`、`gesture.<名>` 有没有打上、读走）；标签怎么变成动作由 PA-Mobs 的 `MobIdlePosesGameTest` 管。
- 要看实际在播什么：服务端 `MobAnimationServer.snapshot(entity)`，客户端录像读 `PlayerAnimationClient.PLAYBACK.entity(id)`。

## 6. 生物剪辑的穿模检查

PA 的动作门禁按玩家骨架查（臂对头、胸、腰），换到别的生物几何上它看不见：傀儡的胸宽、臂粗、头压在肩上，同一段剪辑在玩家身上干净，在傀儡身上会穿。生物剪辑另用本仓的 `scripts/check_mob_clipping.py` 逐帧查。

```
python3 scripts/check_mob_clipping.py --pa <PA 工作树> \
    --case iron_golem:golem_guard --case copper_golem:golem_copper_guard \
    [--animations <生成产物目录>] [--hz 20] [--tolerance 0.5] [--joint-tolerance 1.0] \
    [--markdown out.md] [--json out.json]
```

- `--case <生物>:<剪辑 id>`，几何取 `geo/mob_skeletons.geo.json` 的 `geometry.mob.<生物>`，剪辑默认取 PA 树打包的 `animations/`；导入 PA 之前查生成产物就给 `--animations`。
- 正向运动学和定向盒相交都用 PA 的 `animation_analysis.py`、`analyze_animation.py`（和门禁同一套），骨名必须是 PA 的 27 根骨。
- 部件按头、避雷针、躯干、左右臂、左右腿分组，同组不查，不同组每对方块都查。每对先在静止姿势下算一次重叠作基线，逐帧减掉基线后超过 0.5 像素算穿模；直接相连的一对（肩、胯、颈）放宽到 1 像素。
- 退出码：有超阈值的帧为 1，否则 0。`--markdown` 出每段一行的表（哪对部件、第几帧到第几帧、最深多少），`--json` 出逐帧明细。
- 12 段傀儡剪辑一次约 20 秒（20 Hz 采样）。

**修穿模的做法**（傀儡 12-05 返工的经验）：
1. 先看 JSON 哪对部件、哪段时间，再把那段时间里各通道逐个清零重查（剪辑 JSON 复制一份改 id），找出是哪根骨哪个轴带出来的。
2. 用静态姿势探针（在几何上摆一个姿势、列出穿的部件对）在附近网格搜一个干净的值，取干净区域中间的那个，别贴着边。
3. 按生物比例分开取值（`author_golem_pa.py` 的 `SHAPES`），不要为了一种生物改坏另一种：改完两种都重查。
4. 改完再跑一遍 PA 门禁（slim 骨架也要过）：躲开穿模常常会挪重心、减幅度，门禁的重心、蓄力跟随、多轴检查会跟着变。

**接进 check（12-06 起）**：Gradle 任务 `checkMobClipping` 挂在 `check` 上，作为普通检查任务跑（约 20 秒），不进 PA 的 `checkAnimationGates`。它按清单 `scripts/mob_clipping_cases.json` 查：每种生物（键是 `geometry.mob.<生物>`）列它会播的自有剪辑，`tolerance`、`joint_tolerance` 按生物给，不给就用脚本默认的 0.5 / 1 像素。剪辑取装配清单给的 PA 树，表写到 `build/reports/mob-clipping.md`；有超阈值的帧任务就失败。

- 新加一种生物或一段替换剪辑：`MobClipSubstitutes` 表里加了，清单里也要加，`MobClipSubstitutesTest.clippingCheckListCoversEverySubstitutedClip` 会核对，漏了单测就红。
- 新生物先在命令行跑一遍（`--config` 或 `--case`）看静止基线和关节放宽够不够；不够就在清单里给这种生物自己的 `joint_tolerance`，不要改脚本默认值、也不要放宽别的生物。
- 手动跑清单：`python3 scripts/check_mob_clipping.py --pa <PA 树> --config scripts/mob_clipping_cases.json [--markdown out.md]`。
