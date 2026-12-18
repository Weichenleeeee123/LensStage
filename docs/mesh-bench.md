# 自由建模评测

LensStage 的核心约束是保留导演从空台生成任意可表达造型的能力。不得把建模限制为从预设库选择或拼装。每次改动都保留自由 DSL、空镜、非建筑组合物和连续修改测试。

## 哪些功能在头显里

- 首次生成用严格语法。圆柱使用 `cylinder(r,h)` 或 `cylinder(r,r,h,segs)`，旧草稿的三参形式仍按上下半径和高度解释。
- 除基础几何、旋转体和自由轮廓外，支持 `along`、`beam`、`panel` 以及有步数上限的数组迭代、只读索引和局部材质。旧场景和新场景共用几何引擎。
- 在线生成失败、物件放不下或局部修改无效时保留当前片场。可重试单件道具，成功修改后可撤销。碰撞检查使用部件包围盒，对凹形和旋转件可能偏保守。
- 头显可选中自建模型，主动点击「联网复核白模」。无论使用内置免费体验网关、Cloud Run 代理（混合路由至 Gemini 多模态 VLM）还是官方直连 DeepSeek 密钥，均可发送全场四视图拼图获取建议；使用自有计费密钥时可能产生调用费用。建议需要手动载入和确认。开发评测的 `--vision` 与 `--correct` 单独控制。

## 装配与空间验收

场景规划先列出 `requirements`，用 `text`、`ids` 和 `count` 把原话对应到独立节点。核对节点是否存在、数量是否正确、重复实例是否分别编号。修正规划时保留原需求。旧方案可省略此字段。模型可能在清单和布景中同时漏掉同一要求，验收仍需对照原话。

复杂 mesh 可在节点上使用 `"joints":[["立柱","横梁"]]`。代码按功能划分 `part`，用 `join` 声明必须直接接触的两组零件。例如

```text
part("立柱") { grounded { box(.12,1,.12) } }
part("横梁") { translate(0,1.04,0) { box(1,.1,.12) } }
join("立柱","横梁")
```

编译器在全部变换完成后，先用包围盒筛选，再沿两组网格的边双向检测三角面。每条连接至少要有一对构件接触。分离的接头要分组命名，跨接件两端分别声明连接。这个检测无法证明机构能运动，也无法识别未声明的功能部件。自动修复须保留已声明的连接。

演员节点的 `under` 引用遮盖物。建模阶段先独立试放演员，拼装后结合其他物件再次求解。通过条件包括碰撞净空和头顶五处向上探测命中遮盖物。转身、移动和复核后的布局仍须满足该关系。对空心结构，检查顶视图有无缺口及侧视图净空。

回放时出现 `Replay diverged` 表示新调用顺序或修复请求与历史记录不同。检查最后一条生成结果和下一次请求内容，不能据此宣称在线修复成功。

## 导演空间测试

在 `mesh_bench.py` 中用 `--suite blocking` 运行独立的空间题库。默认覆盖展厅走位、户外遮盖与柜台两侧的角色关系。使用 `--live` 会产生模型费用，使用 `--replay <旧结果目录>` 可仅回放已有响应。缺少指定关系记录时保留“未验证”状态。回放结果与独立在线生成分开统计。

验收时先看俯视图中的人物、道具和进出路线，再看推荐机位中的角色朝向、视线、遮挡与同框。检查 `behind` 时，subject 是背后的物体，target 是提供朝向的演员。物件数量和物件识别程度仍需人工核对，自动检查不会验证所有语义。

## 局部坐标与补建

- `mirror("x", p)` 和 `mirror("z", p)` 在父坐标系中绕对应的坐标平面反射，例如 X 方向反射后为 `2*p-x`。单参数沿用局部原点。新生成代码里，若同层先用变量定位中心，随后单个镜像位移用同一个变量加减偏移，编译前会将推断的中心写入源码。确实需要绕零点时显式传 0。已有草稿加载时不会运行推断。
- 局部修复使用 `{"find":"原文","replace":"新片段"}`。仅接受唯一匹配，合并后仍执行全量编译、连接与预算检查。连续返回同一失败源码会提前停止。数组可读取 `.length` 或 `.size`。
- 单件失败时，已完成的独立物件和可用基础布景组成部分场景，副本、失去承托物或遮盖物的节点一同待补。部分场景在评测中算未完成。若没有可放置的布景，保留原场景。取消、认证和服务整体故障不会发布部分结果。
- 在导演面板选择「补建缺件」会联网，复用已有规划和成功网格，仅请求失败的造型。补建缓存仅在当前面板和未改动的场景版本中有效，稿件重新打开后不能恢复补建缓存。

## 本地复测

在项目根目录用 JDK 21 和项目 Android 构建环境运行。Python 需要 requests、NumPy、Pillow 10.1+ 及 trimesh。每轮输出到新目录，保留此前结果。以下 PowerShell 示例用时间区分运行记录。

```powershell
$run = Join-Path $env:TEMP ("LensStage-mesh-" + (Get-Date -Format "yyyyMMdd-HHmmss"))
New-Item -ItemType Directory -Path $run
.\gradlew.bat -I tools/mesh_bench.gradle :app:meshBenchClasspath "-PmeshBenchPath=$run/cp.txt"
python -B -m unittest discover -s tools -p "test_mesh*.py"
```

以下命令会调用真实 DeepSeek 服务，使用环境变量或项目本地 .env 的 DEEPSEEK_API_KEY。仅评测内置合成指令。每条通常包含一次规划和一次建模，编译错误最多修复两次。加 `--vision` 会额外发送四视图和指令，使用 deepseek-flash；加 `--correct` 在视觉分低于 80 且有修复建议时最多提出一版新候选，再渲染、复核。视觉回复须读回拼图上的随机校验码，避免代理丢图后照常打分。校验码不保证视觉判断正确。直接调用不经过体验代理，不代表头显端的延迟与可用性。

```powershell
python -B tools/mesh_bench.py --classpath "$run/cp.txt" --out "$run/pilot" --live --cases columns,duel,bike --vision --correct
python -B tools/mesh_report.py "$run/pilot" --out "$run/report.html"
```

完整题库使用 `--cases all`，重复次数使用 `--repeat 1` 到 `--repeat 3`。默认单并发。服务拒绝时停止派发新案例，已在执行的案例可能仍会收到响应。模型调用保存分阶段耗时、返回正文、编译错误和服务返回的 token 用量。输出包含生成代码和本机类路径，分发时使用独立 HTML 即可。

另有[导演口语题库](../tools/director_cases.json)，覆盖空间关系、完整片场、复杂单体、重复件、意图歧义和局部改模。要复测这一组，使用下面的命令。第一条会真实计费，后两条仅处理本地数据。整景有多件自建模型时，每个独立造型各自请求生成与修复，同形副本共用代码。报告默认打开第一个传入的目录。

```powershell
python -B tools/mesh_bench.py --suite director --classpath "$run/cp.txt" --out "$run/live" --live --cases all --vision
python -B tools/mesh_bench.py --suite director --classpath "$run/cp.txt" --out "$run/replay-director" --replay "$run/live" --cases all
python -B tools/mesh_report.py "$run/live" --replay "$run/replay-director" --out "$run/director.html"
```

下面的离线回放不发起网络请求。只使用已有规划、建模、导演修改回复。若新版提前通过，就停止使用后续修复；若旧记录中不存在新版请求的下一阶段，则标为回放分歧。回放不重跑视觉打分或视觉修复。

```powershell
python -B tools/mesh_bench.py --classpath "$run/cp.txt" --out "$run/replay" --replay "$run/pilot" --cases columns,duel,bike
python -B tools/mesh_report.py "$run/pilot" --replay "$run/replay" --out "$run/compare.html"
```

## 如何读报告

初始出模要求从应用规划、DSL 编译和实际摆放得到可渲染场景。检查项包括片场边界、预期人数和有明确宽度标注题目的 ±15% 宽度容差。图像使用实际网格的 CPU 深度光栅化，按统一灯光生成正、侧、顶及推荐机位视图，无法验证设备光照、双目舒适度或运行帧率。分数由视觉模型给出，最终是否符合导演意图需人工判断。报告保留修复前后所有版本，只有提高至少 5 分、意图与几何分未下降且候选没有检查异常时才提示人工复核。

2026 年 12 月 12–13 日两轮相同的 30 题分别有 14、21 条出模。两轮之间调整过引擎和建模提示，不能合并成同一版本的重复试验。第二轮有 1 次网络错误、2 次 HTTP 402，其中 1 次出现在改模阶段。新版本重放两轮回复分别有 16、24 条出模。仍需处理复杂结构的悬空与遮挡。三环纪念碑和鲸骨架等自由造型应作为持续回归题。

2026 年 12 月 18 日 2.0.0 发布版本（代码基线 `5a97133`）进一步补充了 Pass 2 视锥内道具陈设（`SceneDresser`，含桌面射线落高、近墙吸附与屋顶/高物体 `on` 支撑面屏蔽）、参数化 `plant()`/`tree()` 植物原语、防 `y=0` 坍塌堆叠校验、截断循环前缀挽救以及室内眼平防切面机位约束。7 场导演真链路基准（`gallery-1`、`cafe-1`、`courtyard-1`、`garage-1`、`reception-1`、`kiosk-1`、`pier-1`）在实时造景中全部编译通过（7/7，0 警告），JVM 单测提升至 60 套件 353 项全通过。
