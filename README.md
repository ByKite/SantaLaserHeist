# 圣诞大盗：激光潜行（Santa's Laser Heist）

> **一句话定位**：面向 PICO Space Pro 全彩透视用户，把真实卧室、宿舍或客厅变成圣诞老人的立体激光金库——下腰、侧身、钻洞穿过贴墙光阵，亲手破解三环黄铜金库偷走礼盒，再在全屋红警扫射下捧着礼盒冲回起点（参赛作品：PICO × TRAE「圣诞空间奇境」空间作品征集赛）。

- **应用包名 / 版本**：`com.bykite.laserheist` · `V1.0.3`（`minSdk 35` / `DefaultWindowContainer` 透视大厅 + `StageStyle.Full` 360° 圣诞金库）
- **开发框架**：PICO Spatial SDK `6.3.4` · Kotlin `2.0.0` · Jetpack Compose Spatial UI
- **目标赛道**：PICO × TRAE「圣诞空间奇境」空间作品征集赛

> **首关模拟器实录 · 14.5 秒 A 级战报（1 次警报 · 极限擦身 ×2）** — 潜入穿激光 → 破三环陀螺金库 → 红警折返冲回起点，你能在红警扫射下打出零触碰 S 级吗？

| 潜入阶段：四层体积激光与顶部战况栏 | 清场胜利战报：首通新纪录与极限擦身连击 |
| :---: | :---: |
| ![潜入阶段：四层体积激光与顶部战况栏](docs/screenshots/02-infiltrate-lasers.png) | ![清场胜利战报：首通新纪录与极限擦身连击徽章](docs/screenshots/03-victory-scoreboard.png) |

---

## 1. 为什么做这个玩法

同类圣诞空间作品大多停留在“屋里摆树看雪”的静态观赏模式，缺少前 3 秒的动作冲击，也很难让其他持机玩家拍出有差异化的挑战视频。

《圣诞大盗：激光潜行》把真实卧室、宿舍或客厅改造成 15 秒级节奏的圣诞谍战现场：
- **潜入阶段**：左右实墙上的黄铜炮塔从近到远逐排合闸（`0.90s`），射出红、绿、金三色体积激光。头或手靠近激光 `24 cm` 内，光束上会滑出近距预警环，逼近 `16 cm` 内响起高压电弧声；擦着光束 `11 cm` 内安全脱身，还会触发「极限擦身」火花连击（0 警报且擦身 `≥2` 次解锁「极影零触碰」）。
- **破库与红警撤离**：探手伸入旋转三环黄铜陀螺仪，随锁芯 25% / 50% / 75% 三声棘轮咔哒破解金库。礼盒吸到右手掌心的瞬间，全屋灯光切入红警加速扫射（首关即追加红警专属上下扫射光束），鲁道夫哨兵无人机开启扫视，玩家必须捧着礼盒折返雪花起点阵完成撤离（五关 S 级基准时长 `14–23s`）。
- **小房间安全适配**：内置「宿舍紧凑 `2.15m` / 客厅标准 `2.85m` / 大空间 `3.60m`」三档走廊，自动按站立眼高（`1.32m–1.88m`）缩放中高激光高度，低矮跨栏激光保持物理离地高度不变；前方实墙不足 `1.83m` 时自动拦截开局并提示转身重置朝向，同时严格校验玩家离开起点撤离圈后才可破库，杜绝原地刷 S 级。

![大厅左停靠选关与居中无遮挡金库主景](docs/screenshots/01-lobby-briefing.png)

---

## 2. 关键实测指标

| 指标 | 当前实测结果 | 说明与复现路径 |
| :--- | :---: | :--- |
| 纯 Kotlin 核心单测 | **39 / 39 通过**（0 失败，含宽间距 S 型 5 关切片扫描、90 Hz 连续往返通关回放与近墙拦截） | `./gradlew testDebugUnitTest --no-daemon` |
| 碰撞核心函数零分配 | **0 字节 / 次**（仅限 `BodyCollisionSolver.evaluateInto` 热路径；12 束激光 + 双手连续扫掠，预热后两轮各 10 万次） | `BodyCollisionSolver.kt` + JVM `ThreadMXBean` |
| PICO Space Pro 真机帧率 | **90 / 90 FPS 满帧稳态**（`PB3110MGL8200571B` 实测 `FrmCpu 1.77–2.47ms`、`FrmGpu 8.51–11.34ms`、`Stuck=0`、`AppSW=off`） | `adb logcat -s PxrMetric:I`（7 网格静态合批） |
| Release 构建与 Lint | **0 错误**，未签名 Release APK 体积 `32.05 MiB`（本地签名装机包 `32.09 MiB`） | `./gradlew assembleRelease lintVitalRelease --no-daemon` |
| 自建 PBR 3D 资产 | **5 套 GLB**（炮塔 `3,586` 面 / 金库基座 `4,490` 面 / 鲁道夫无人机 `4,770` 面 / 起点阵 `3,736` 面 / 圣诞礼盒 `9,499` 面·`416 KiB`） | `app/src/main/assets/models/`，32 处炮塔共享 GPU 材质实例 |
| 定制 3D 空间拟音 | **8 条 48 kHz 16-bit WAV**（1 环境音 + 7 空间发射器，单线程串行 IO + 冷却节流） | `app/src/main/assets/audio/`、`HeistAudioController.kt` |
| 模拟器端到端与持久化 | `Pico_Emulator_6_3` 冷启 `2.02s–2.42s`（`glbs=5/5`），强停冷重启后关卡战绩与房间档位完整恢复 | `HeistRecordStore.kt` + 上方 3 张模拟器实录图 |

> 真机实测说明：`V1.0.2–V1.0.3` 已在 PICO Space Pro（`PB3110MGL8200571B`）实机验证「透视大厅选关 → 点开始切入全沉浸金库 → 90/90 FPS 稳态运行 → 退出或系统 Home 重进自动清理残留并回到透视大厅」完整闭环，首帧锚定世界坐标后转头与走动零漂移；`V1.0.3` 同步换新潜行圣诞大盗 3D 应用图标。

---

## 3. 系统架构与核心数据流

```mermaid
flowchart LR
  Sensor["PICO 6DoF 头手追踪 + 实墙 Mesh / 地面 Plane"] --> Bridge["空间感知桥接 (DualHandBodyTracker / RoomWallSenseBridge)"]
  Bridge --> Core["纯 Kotlin 潜行核心 (CorridorFrame / BodyCollisionSolver / HeistGameController)"]
  Core --> Pool["预池化 3D 渲染层 (16 激光束 / 32 炮塔 / 金库陀螺 / 无人机 / 粒子池)"]
  Core --> Audio["生命周期安全 3D 音频 (HeistAudioController · 8 轨串行 IO)"]
  Core --> Store["本地持久化 (HeistRecordStore · SharedPreferences)"]
  Core --> UI["固定尺寸空间毛玻璃面板 (LaserHeistUi · 防 BufferQueue 重建)"]
```

### 核心工程细节
- **蹲姿保护、高速挥手防穿模与追踪分离**：玩家下蹲钻高激光时，躯干胶囊底部自动抬升至 `floorY + 0.42m + 躯干半径`，避免误触 `0.34m` 脚踝激光；双手采用上一帧到当前帧连续扫掠线段检测（过滤 `<= 1cm` 抖动与 `> 45cm` 跟踪瞬移），防止快速挥手穿透 `8mm` 细光束；物理碰撞与破库仅读取当前帧有效手部追踪，短时遮挡不会继续自动破库或产生幽灵警报。
- **垂直实墙锚定与双向潜行守卫**：`RoomWallSenseBridge` 使用 `CollisionCastHitMode.ALL` 过滤 `|normal.y| > 0.65` 的地面、床面与桌面，将炮塔沿光束方向锚定在垂直墙面交点；开局前探测前方实墙距离，净距不足 `1.83m` 时拦截开局并引导转向重置；同时要求开局归位起点且必须离开 `0.58m` 撤离圈后才允许在 `0.82m` 臂展内破库，确保完整双向折返。
- **相位连续红警时钟与 XR 渲染护栏**：单调激光动画时钟仅对进入红警后的增量时间施加 `1.24×` 加速，消除切换瞬间的脉冲跳相；无实墙网格时扫射激光按每帧逻辑步长实时更新（不受实墙射线 `45 Hz` 节流）；单主方向光 + 128px 烘焙 IBL、零实时点光源、零地面实时阴影；Compose 面板固定外框尺寸（大厅/战报 `730×426dp`，局内顶栏 `544×84dp`），录屏纯净模式下支持捏合点击脚下起点圆盘随时返回大厅。

---

## 4. PICO Spatial SDK 原生集成点

| PICO Spatial SDK 能力 | 源码位置 | 不可替代性说明 |
| :--- | :--- | :--- |
| `DefaultWindowContainer` + `StageStyle.Full` 双容器切换 | `app/src/main/AndroidManifest.xml`、`Main.kt` | 启动停留在现实透视大厅面板选关，点击「开始潜行」才切入 360° 圣诞午夜金库，退出自动回大厅并同步成绩 |
| `PlaneTrackingManager` 地面高度感知 | `spatial/RoomWallSenseBridge.kt` | 启动沉浸前捕捉真实地面 `floorY`，首帧一次性世界锁定整座金库大厅与起终点 |
| `HMDTrackingProvider` & `HandTrackingProvider` | `spatial/DualHandBodyTracker.kt` | 实时读取头部 6DoF 与左右手 `PALM / WRIST / INDEX_TIP`，驱动四部位碰撞与掌心托举战利品 |
| Spatial ECS + `Entity.clone(shouldShareMaterialInstance)` | `spatial/LaserHeistEngine.kt` | 32 门墙面炮塔共享 GPU 材质实例，预池化更新避免运行期资产重建 |
| `AttachmentPanel` + `backgroundMaterial` + `spatialHoverEffect` | `ui/LaserHeistUi.kt` | 近视友好大字号空间毛玻璃交互，提供原生手势悬停缩放反馈 |
| `AmbientAudioComponent` & `ObjectAudioComponent` | `audio/HeistAudioEngine.kt` | 警报、电弧、锁芯棘轮与红警音精确发自碰撞点与金库空间坐标 |

---

## 5. 快速开始（Quick Start）

环境要求：JDK 17+（测试环境为 JDK 21）、Android SDK Platform 35。

```bash
git clone https://github.com/ByKite/SantaLaserHeist.git
cd SantaLaserHeist

# 1. 运行纯 Kotlin 核心 39 项单元测试（无需连接头显）
./gradlew testDebugUnitTest --no-daemon

# 2. 构建未签名 Release APK 并执行 Lint 检查
./gradlew assembleRelease lintVitalRelease --no-daemon
```

产物路径：`app/build/outputs/apk/release/app-release-unsigned.apk`（Windows 下请使用 `.\gradlew.bat`）。

---

## 6. 开源许可

MIT License
