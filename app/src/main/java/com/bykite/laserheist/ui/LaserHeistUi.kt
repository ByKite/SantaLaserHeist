package com.bykite.laserheist.ui

import android.os.Build
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bykite.laserheist.HEIST_STAGE_ID
import com.bykite.laserheist.core.CorridorPreset
import com.bykite.laserheist.core.HeistGameController
import com.bykite.laserheist.core.HeistGrade
import com.bykite.laserheist.core.HeistPhase
import com.bykite.laserheist.core.HeistUiState
import com.bykite.laserheist.core.LevelCatalog
import com.bykite.laserheist.platform.HeistSessionBridge
import com.bykite.laserheist.platform.LaunchActivity
import com.bykite.laserheist.spatial.LaserHeistEngine
import com.bykite.laserheist.spatial.LaserHeistTickSystem
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.core.platform.SpatialBuild
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.dsl.registerSystem
import com.pico.spatial.ui.foundation.dsl.unregisterSystem
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spring as hoverSpring
import com.pico.spatial.ui.foundation.material.backgroundMaterial
import com.pico.spatial.ui.graphics.SpatialHoverStyle
import com.pico.spatial.ui.platform.Material
import com.pico.spatial.ui.platform.ability.UpperLimbRenderMode
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.WindowContainerScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private const val TAG = "LaserHeistUi"
private const val ATTACHMENT_VICTORY_ID = "laser_heist_victory_panel"
private const val ATTACHMENT_HUD_ID = "laser_heist_hud_pill"

private val PanelObsidian = Color(0xDC0A1816)
private val CardDarkGlass = Color(0xC0112622)
private val GoldAccent = Color(0xFFFFD35A)
private val CrimsonGlow = Color(0xFFFF3654)
private val EmeraldGlow = Color(0xFF28F296)
private val SubtleBorder = Color(0x77FFD35A)
private val TextPrimary = Color(0xFFF8FBFA)
private val TextSecondary = Color(0xD6CAE0D8)

/**
 * Mixed-Reality Passthrough Lobby Window (`DefaultWindowContainer`, `780dp × 480dp`):
 *  - Launches cleanly in real-room passthrough with ZERO premature immersion.
 *  - Lets the player pick one of 5 wide-spacing S-curve levels, room preset, clean-shot mode, and audio.
 *  - Only opens the Full-Immersion 360° Christmas Vault Stage when tapping "开始潜行"!
 */
@Composable
fun WindowContainerScope.LaserHeistLobbyWindow() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    val config by HeistSessionBridge.config.collectAsState()

    val isEmulator = remember {
        SpatialBuild.isSpatialPlatform() &&
            (Build.FINGERPRINT.contains("emulator") || Build.PRODUCT.contains("emulator"))
    }
    var hasPerms by remember {
        mutableStateOf(
            LaunchActivity.hasSpatialDataPermission(context) &&
                LaunchActivity.hasHandTrackingPermission(context),
        )
    }
    var openingStage by remember { mutableStateOf(false) }
    var stageTip by remember { mutableStateOf<String?>(null) }

    val refreshPerms = remember(context) {
        {
            hasPerms = LaunchActivity.hasSpatialDataPermission(context) &&
                LaunchActivity.hasHandTrackingPermission(context)
        }
    }

    LaunchedEffect(Unit) {
        HeistSessionBridge.ensureLoaded(context)
        refreshPerms()
        if (!isEmulator && !hasPerms) {
            delay(450L)
            refreshPerms()
            if (!hasPerms) LaunchActivity.requestPermissionsFromUi()
        }
    }

    DisposableEffect(lifecycleOwner, refreshPerms, nav, scope) {
        LaunchActivity.onPermissionsChangedListener = refreshPerms
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshPerms()
                // If the user left Full Immersion via system Home without tapping "退出",
                // Stage received ON_STOP (stageForeground=false) while remaining paused in background;
                // clean up that lingering Stage so the icon never gets stuck on a zombie task.
                val cfg = HeistSessionBridge.config.value
                if (!openingStage && cfg.inStage && !cfg.stageForeground) {
                    scope.launch {
                        runCatching { nav.closeStage() }
                        HeistSessionBridge.setInStage(false)
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            if (LaunchActivity.onPermissionsChangedListener === refreshPerms) {
                LaunchActivity.onPermissionsChangedListener = null
            }
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val mission = remember(config.missionId) { LevelCatalog.getMission(config.missionId) }
    val shape = RoundedCornerShape(30.dp)
    val bounds = Modifier.windowConstraints(780.dp, 480.dp)

    PicoTheme {
        if (config.stageForeground) {
            // Keep the 2D Lobby invisible & collapsed while the 360° Christmas Vault Stage is foregrounded,
            // so its frosted system backplate never floats behind the player when turning 180° in StageStyle.Mixed.
            Box(modifier = Modifier.windowConstraints(1.dp, 1.dp))
            return@PicoTheme
        }
        Box(
            modifier = bounds
                .clip(shape)
                .background(PanelObsidian, shape)
                .border(1.8.dp, SubtleBorder, shape)
                .padding(horizontal = 28.dp, vertical = 22.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Header: Title + Status Badge
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "🎄 圣诞大盗：激光潜行",
                            fontSize = 31.sp,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                        )
                        Text(
                            text = "在现实空间先选好关卡与场地，点击「开始潜行」即进入 360° 圣诞金库",
                            fontSize = 17.sp,
                            color = TextSecondary,
                        )
                    }
                    if (!isEmulator && !hasPerms) {
                        SpatialGlassChip(
                            text = "开启手势与空间权限",
                            selected = true,
                            accent = GoldAccent,
                            modifier = Modifier.width(184.dp).height(44.dp),
                            onClick = { LaunchActivity.requestPermissionsFromUi() },
                        )
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (config.totalZeroTouchMissions > 0) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0x3DFFD35A))
                                        .border(1.dp, GoldAccent, RoundedCornerShape(14.dp))
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                ) {
                                    Text(
                                        text = "零触碰 ${config.totalZeroTouchMissions}/5",
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = GoldAccent,
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0x4428F296))
                                    .border(1.dp, EmeraldGlow, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = "透视大厅就绪",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = EmeraldGlow,
                                )
                            }
                        }
                    }
                }

                // Row 1: 5 Handcrafted Wide-Spacing S-Curve Missions
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "第 ${mission.id} 关「${mission.titleZh}」 · ${mission.subtitleZh}",
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = GoldAccent,
                            maxLines = 1,
                        )
                        Text(
                            text = "★".repeat(mission.stars) + "☆".repeat(5 - mission.stars),
                            fontSize = 20.sp,
                            color = GoldAccent,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        LevelCatalog.missions.forEach { m ->
                            val selected = config.missionId == m.id
                            val rec = config.records[m.id]
                            val label = if (rec != null) {
                                "${m.id}·${m.titleZh.take(2)} [${rec.bestGrade.code}]"
                            } else {
                                "${m.id}·${m.titleZh.take(2)}"
                            }
                            SpatialGlassChip(
                                text = label,
                                selected = selected,
                                accent = if (selected) CrimsonGlow else EmeraldGlow,
                                modifier = Modifier.weight(1f).height(56.dp),
                                onClick = {
                                    stageTip = null
                                    HeistSessionBridge.selectMission(m.id)
                                },
                            )
                        }
                    }
                }

                // Row 2: Room Corridor Size Preset
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CorridorPreset.entries.forEach { preset ->
                        val selected = config.preset == preset
                        SpatialGlassChip(
                            text = "${preset.labelZh} ${preset.sizeHintZh}",
                            selected = selected,
                            accent = GoldAccent,
                            modifier = Modifier.weight(1f).height(54.dp),
                            onClick = {
                                stageTip = null
                                HeistSessionBridge.selectPreset(preset)
                            },
                        )
                    }
                }

                // Tip Strip
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(CardDarkGlass)
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    val hasErr = stageTip != null
                    Text(
                        text = stageTip ?: if (config.cleanShotMode) {
                            "🎬 录屏纯净已开：沉浸内隐藏顶栏；点按脚下雪花阵可随时退出回透视大厅"
                        } else {
                            "✨ 进入沉浸金库后场景自动锁定地面（绝不随头晃动）：躲激光 → 伸手偷礼盒 → 冲回雪花阵"
                        },
                        fontSize = 17.sp,
                        color = if (hasErr) CrimsonGlow else TextPrimary,
                        fontWeight = if (hasErr) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }

                // Bottom CTA Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            if (openingStage) return@Button
                            openingStage = true
                            stageTip = null
                            scope.launch {
                                try {
                                    val result = nav.openStage(
                                        id = HEIST_STAGE_ID,
                                        style = StageStyle.Mixed,
                                        upperLimbRenderMode = UpperLimbRenderMode.Visible,
                                    )
                                    Log.i(TAG, "openStage($HEIST_STAGE_ID) -> $result")
                                    val resStr = result.toString()
                                    if (resStr.contains("Reject", ignoreCase = true) ||
                                        resStr.contains("Fail", ignoreCase = true) ||
                                        resStr.contains("Deny", ignoreCase = true)
                                    ) {
                                        stageTip = "⚠️ 沉浸空间未打开（$resStr），请再试一次"
                                    } else {
                                        // Minimize the 2D Passthrough Lobby window so zero frosted glass floats behind
                                        // the player while sprinting back during Red Alert in StageStyle.Mixed.
                                        runCatching { nav.minimizeWindowContainer() }
                                    }
                                } catch (e: RuntimeException) {
                                    Log.e(TAG, "openStage failed", e)
                                    stageTip = "⚠️ 无法打开沉浸空间：${e.message ?: "请重试"}"
                                } finally {
                                    openingStage = false
                                }
                            }
                        },
                        enabled = !openingStage,
                        modifier = Modifier
                            .weight(1.65f)
                            .height(70.dp)
                            .spatialHoverEffect(SpatialHoverStyle.Highlight)
                            .spatialHoverEffect { ctx ->
                                animation(hoverSpring()) {
                                    scale(if (ctx.isActive) 1.04f else 1.0f)
                                }
                            },
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CrimsonGlow,
                            contentColor = Color.White,
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp),
                    ) {
                        Text(
                            text = if (openingStage) "⏳ 正在进入圣诞金库…" else "🚀 开始潜行 · 进入圣诞金库",
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }

                    SpatialGlassChip(
                        text = if (config.cleanShotMode) "录屏纯净:开" else "录屏纯净:关",
                        selected = config.cleanShotMode,
                        accent = GoldAccent,
                        modifier = Modifier.weight(0.72f).height(70.dp),
                        onClick = { HeistSessionBridge.toggleCleanShotMode() },
                    )

                    SpatialGlassChip(
                        text = if (config.muted) "🔇 静音" else "🔊 音效",
                        selected = !config.muted,
                        accent = EmeraldGlow,
                        modifier = Modifier.width(126.dp).height(70.dp),
                        onClick = { HeistSessionBridge.toggleMuted() },
                    )
                }
            }
        }
    }
}

/**
 * Full-Immersion 360° Christmas Midnight Vault Stage (`Stage(id = HEIST_STAGE_ID)`):
 *  - Opens ONLY when the player starts a heist from the Passthrough Lobby Window.
 *  - Anchors once on entry, runs at buttery 90 FPS, and returns cleanly to Passthrough Lobby via `nav.closeStage()`.
 */
@Composable
fun LaserHeistImmersionStage() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    val engine = remember { LaserHeistEngine() }

    val uiState by engine.uiState.collectAsState()
    var exiting by remember { mutableStateOf(false) }

    val exitToLobby: () -> Unit = remember(nav, scope) {
        {
            if (!exiting) {
                exiting = true
                scope.launch {
                    runCatching { nav.restoreWindowContainer() }
                    runCatching { nav.closeStage() }
                        .onFailure { Log.w(TAG, "closeStage failed: ${it.message}") }
                    exiting = false
                }
            }
        }
    }

    DisposableEffect(engine, exitToLobby) {
        engine.onRequestExitToLobby = exitToLobby
        HeistSessionBridge.setInStage(true)
        HeistSessionBridge.setStageForeground(true)
        onDispose {
            engine.onRequestExitToLobby = null
            HeistSessionBridge.setStageForeground(false)
            HeistSessionBridge.setInStage(false)
        }
    }

    LaunchedEffect(engine) {
        try {
            engine.prepareAndStart(context)
            registerSystem<LaserHeistTickSystem>()
            engine.audio.loadAndPrepare()
            engine.audio.playAmbient()
            awaitCancellation()
        } finally {
            withContext(NonCancellable) {
                runCatching { unregisterSystem<LaserHeistTickSystem>() }
                runCatching { engine.stop() }
            }
        }
    }

    DisposableEffect(lifecycleOwner, engine) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> HeistSessionBridge.setStageForeground(true)
                Lifecycle.Event.ON_PAUSE -> engine.onLifecyclePause()
                Lifecycle.Event.ON_RESUME -> {
                    HeistSessionBridge.setStageForeground(true)
                    engine.onLifecycleResume()
                }
                Lifecycle.Event.ON_STOP -> HeistSessionBridge.setStageForeground(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    SpatialView(
        modifier = Modifier.pointerInput(engine, context) {
            detectSpatialTapGesture(context, TargetEntity.any()) { tap ->
                engine.handleSpatialTap(tap.targetEntity)
            }
        },
        initial = { content, attachments ->
            content.addEntity(engine.audio.root)
            content.addEntity(engine.worldRoot)

            attachments.entity(ATTACHMENT_VICTORY_ID)?.apply {
                setName(ATTACHMENT_VICTORY_ID)
                components[TransformComponent::class.java]?.position = Vector3.ZERO
                engine.victoryDockHolder.addChild(this)
            }
            attachments.entity(ATTACHMENT_HUD_ID)?.apply {
                setName(ATTACHMENT_HUD_ID)
                components[TransformComponent::class.java]?.position = Vector3.ZERO
                engine.hudPillHolder.addChild(this)
            }
        },
        attachments = {
            AttachmentPanel(id = ATTACHMENT_VICTORY_ID) {
                PicoTheme {
                    VictoryScoreboardPanel(
                        uiState = uiState,
                        onReplay = { engine.replayMission() },
                        onNextMission = { engine.nextMission() },
                        onExitToLobby = exitToLobby,
                    )
                }
            }
            AttachmentPanel(id = ATTACHMENT_HUD_ID) {
                PicoTheme {
                    InHeistMinimalHudPill(
                        uiState = uiState,
                        onRecenter = { engine.recenterAndRestartMission() },
                        onExitToLobby = exitToLobby,
                    )
                }
            }
        },
    )
}

/**
 * Fixed-footprint (`730dp × 426dp`) Victory Scoreboard AttachmentPanel.
 * Shown ONLY in `HeistPhase.VICTORY` cleanly in front of the player when returning to the Start Pad.
 */
@Composable
private fun VictoryScoreboardPanel(
    uiState: HeistUiState,
    onReplay: () -> Unit,
    onNextMission: () -> Unit,
    onExitToLobby: () -> Unit,
) {
    val showVictory = uiState.phase == HeistPhase.VICTORY
    val shape = RoundedCornerShape(30.dp)
    val grade = uiState.lastGrade ?: HeistGrade.A
    val isShadowPhantom = uiState.alarmCount == 0 && uiState.nearMissCount >= 2
    val badgeLabel = if (isShadowPhantom) "极影零触碰" else grade.badgeZh
    val gradeColor = when (grade) {
        HeistGrade.S -> GoldAccent
        HeistGrade.A -> EmeraldGlow
        HeistGrade.B -> CrimsonGlow
    }

    Box(
        modifier = Modifier
            .width(730.dp)
            .height(426.dp)
            .alpha(if (showVictory) 1f else 0f)
            .clip(shape)
            .backgroundMaterial(showVictory, Material.Thin)
            .background(PanelObsidian, shape)
            .border(1.6.dp, SubtleBorder, shape)
            .padding(horizontal = 26.dp, vertical = 22.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "🎁 圣诞大盗：激光潜行 · 潜行大捷",
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                color = GoldAccent,
                maxLines = 1,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(CardDarkGlass)
                    .border(1.5.dp, gradeColor, RoundedCornerShape(22.dp))
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "第 ${uiState.missionId} 关 · ${uiState.missionTitleZh}（全关零触碰 ${uiState.totalZeroTouchMissions}/5）",
                        fontSize = 19.sp,
                        color = TextSecondary,
                    )
                    Text(
                        text = badgeLabel,
                        fontSize = 31.sp,
                        fontWeight = FontWeight.Bold,
                        color = gradeColor,
                    )
                    Text(
                        text = if (uiState.alarmCount == 0) {
                            "✨ 全程零触碰，圣诞老人毫无察觉！"
                        } else {
                            "⚡ 触发警报 ${uiState.alarmCount} 次，惊险带走礼盒！"
                        },
                        fontSize = 18.sp,
                        color = TextPrimary,
                    )
                    if (uiState.isNewRecord || uiState.nearMissCount > 0) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (uiState.isNewRecord) {
                                val delta = uiState.bestTimeDeltaSec
                                val recText = if (delta != null && delta < -0.05f) {
                                    "🏆 新纪录 -${HeistGameController.formatSec(abs(delta))}"
                                } else {
                                    "🏆 首通新纪录"
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0x3DFFD35A))
                                        .border(1.dp, GoldAccent, RoundedCornerShape(10.dp))
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text(text = recText, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = GoldAccent)
                                }
                            }
                            if (uiState.nearMissCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0x44FF3654))
                                        .border(1.dp, CrimsonGlow, RoundedCornerShape(10.dp))
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = "🔥 极限擦身 ×${uiState.nearMissCount}",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFFFD8DE),
                                    )
                                }
                            }
                        }
                    }
                }

                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "${grade.code} 级",
                        fontSize = 54.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = gradeColor,
                    )
                    Text(
                        text = "用时 ${HeistGameController.formatSec(uiState.lastClearTimeSec)}",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Button(
                    onClick = onNextMission,
                    modifier = Modifier
                        .weight(1.25f)
                        .height(68.dp)
                        .spatialHoverEffect(SpatialHoverStyle.Highlight)
                        .spatialHoverEffect { ctx ->
                            animation(hoverSpring()) {
                                scale(if (ctx.isActive) 1.05f else 1.0f)
                            }
                        },
                    shape = RoundedCornerShape(20.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CrimsonGlow,
                        contentColor = Color.White,
                    ),
                ) {
                    Text(text = "🚀 挑战下一关", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
                SpatialGlassChip(
                    text = "↻ 再刷零触碰",
                    selected = true,
                    accent = GoldAccent,
                    modifier = Modifier.weight(0.95f).height(68.dp),
                    onClick = onReplay,
                )
                SpatialGlassChip(
                    text = "退出回大厅",
                    selected = false,
                    accent = EmeraldGlow,
                    modifier = Modifier.weight(0.85f).height(68.dp),
                    onClick = onExitToLobby,
                )
            }
        }
    }
}

/**
 * Fixed-footprint (`648dp × 84dp`) diegetic overhead HUD floating during active heist.
 * Includes manual "↻ 重置" (only way to re-anchor corridor) and "退出" (closes Stage back to Passthrough Lobby).
 */
@Composable
private fun InHeistMinimalHudPill(
    uiState: HeistUiState,
    onRecenter: () -> Unit,
    onExitToLobby: () -> Unit,
) {
    val showPill = uiState.phase != HeistPhase.LOBBY &&
        uiState.phase != HeistPhase.VICTORY &&
        !uiState.cleanShotMode
    val isEscape = uiState.phase == HeistPhase.ESCAPE_RED_ALERT
    val borderColor = if (isEscape) CrimsonGlow else GoldAccent
    val pillShape = RoundedCornerShape(24.dp)
    val statusText = buildString {
        append(if (uiState.alarmCount == 0) "✨ 零触碰" else "⚡ ${uiState.alarmCount}次")
        if (uiState.nearMissCount > 0) append(" · 🔥×${uiState.nearMissCount}")
    }

    Row(
        modifier = Modifier
            .width(648.dp)
            .height(84.dp)
            .alpha(if (showPill) 1f else 0f)
            .clip(pillShape)
            .backgroundMaterial(showPill, Material.Thin)
            .background(if (isEscape) Color(0xCC330810) else PanelObsidian, pillShape)
            .border(1.8.dp, borderColor, pillShape)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = when {
                uiState.waitingForStartPad -> "🚶 先站回脚下雪花阵"
                uiState.phase == HeistPhase.ARMING -> "🚨 激光点亮！准备潜行"
                uiState.phase == HeistPhase.ESCAPE_RED_ALERT -> "🚨 红警！冲回雪花阵"
                uiState.vaultCrackProgress > 0.05f -> "🔓 别松手 ${(uiState.vaultCrackProgress * 100).toInt()}%"
                else -> "躲激光→摸对面礼盒"
            },
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = if (isEscape) CrimsonGlow else GoldAccent,
            maxLines = 1,
        )

        Text(
            text = HeistGameController.formatSec(uiState.elapsedSec),
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
            maxLines = 1,
        )

        Text(
            text = statusText,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (uiState.alarmCount == 0) EmeraldGlow else CrimsonGlow,
            maxLines = 1,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onRecenter,
                modifier = Modifier
                    .width(92.dp)
                    .height(48.dp)
                    .spatialHoverEffect(SpatialHoverStyle.Highlight),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0x44FFD35A),
                    contentColor = GoldAccent,
                ),
                contentPadding = PaddingValues(horizontal = 6.dp),
            ) {
                Text(text = "↻ 重置", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GoldAccent)
            }

            Button(
                onClick = onExitToLobby,
                modifier = Modifier
                    .width(86.dp)
                    .height(48.dp)
                    .spatialHoverEffect(SpatialHoverStyle.Highlight),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0x55FFFFFF),
                    contentColor = TextPrimary,
                ),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text(text = "退出", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            }
        }
    }
}

@Composable
private fun SpatialGlassChip(
    text: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val bg = if (selected) accent.copy(alpha = 0.28f) else CardDarkGlass
    val borderCol = if (selected) accent else Color(0x44FFFFFF)
    Button(
        onClick = onClick,
        modifier = modifier
            .border(1.4.dp, borderCol, RoundedCornerShape(16.dp))
            .spatialHoverEffect(SpatialHoverStyle.Highlight)
            .spatialHoverEffect { ctx ->
                animation(hoverSpring()) {
                    scale(if (ctx.isActive) 1.06f else 1.0f)
                }
            },
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = bg,
            contentColor = TextPrimary,
        ),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            fontSize = 18.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color.White else TextPrimary,
            maxLines = 1,
        )
    }
}
