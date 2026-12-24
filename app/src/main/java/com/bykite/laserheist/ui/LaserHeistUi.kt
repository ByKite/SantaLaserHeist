package com.bykite.laserheist.ui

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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.bykite.laserheist.core.CorridorPreset
import com.bykite.laserheist.core.HeistGameController
import com.bykite.laserheist.core.HeistGrade
import com.bykite.laserheist.core.HeistPhase
import com.bykite.laserheist.core.HeistUiState
import com.bykite.laserheist.core.LevelCatalog
import com.bykite.laserheist.platform.LaunchActivity
import com.bykite.laserheist.spatial.LaserHeistEngine
import com.bykite.laserheist.spatial.LaserHeistTickSystem
import kotlin.math.abs
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Vector3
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val ATTACHMENT_LOBBY_ID = "laser_heist_lobby_panel"
private const val ATTACHMENT_HUD_ID = "laser_heist_hud_pill"

private val PanelObsidian = Color(0xCC0A1816)
private val CardDarkGlass = Color(0xB8112622)
private val GoldAccent = Color(0xFFFFD35A)
private val CrimsonGlow = Color(0xFFFF3654)
private val EmeraldGlow = Color(0xFF28F296)
private val SubtleBorder = Color(0x66FFD35A)
private val TextPrimary = Color(0xFFF8FBFA)
private val TextSecondary = Color(0xCCCAE0D8)

@Composable
fun LaserHeistStage() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val engine = remember { LaserHeistEngine() }

    val uiState by engine.uiState.collectAsState()
    val permissions by engine.permissions.collectAsState()
    val roomEstimate by engine.roomEstimate.collectAsState()
    val usingHands by engine.usingHandTracking.collectAsState()
    val muted by engine.muted.collectAsState()
    val ready by engine.ready.collectAsState()

    val requestPermissionsSafely = remember {
        { LaunchActivity.requestPermissionsFromUi() }
    }

    LaunchedEffect(engine) {
        try {
            engine.prepareAndStart(context)
            registerSystem<LaserHeistTickSystem>()
            engine.audio.loadAndPrepare()
            engine.audio.playAmbient()
            if (!engine.isEmulator &&
                (!LaunchActivity.hasSpatialDataPermission(context) || !LaunchActivity.hasHandTrackingPermission(context))
            ) {
                delay(550L)
                if (!LaunchActivity.hasSpatialDataPermission(context) || !LaunchActivity.hasHandTrackingPermission(context)) {
                    requestPermissionsSafely()
                }
            }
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
                Lifecycle.Event.ON_PAUSE -> engine.onLifecyclePause()
                Lifecycle.Event.ON_RESUME -> engine.onLifecycleResume()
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

            attachments.entity(ATTACHMENT_LOBBY_ID)?.apply {
                setName(ATTACHMENT_LOBBY_ID)
                components[TransformComponent::class.java]?.position = Vector3.ZERO
                engine.lobbyDockHolder.addChild(this)
            }
            attachments.entity(ATTACHMENT_HUD_ID)?.apply {
                setName(ATTACHMENT_HUD_ID)
                components[TransformComponent::class.java]?.position = Vector3.ZERO
                engine.hudPillHolder.addChild(this)
            }
        },
        attachments = {
            AttachmentPanel(id = ATTACHMENT_LOBBY_ID) {
                PicoTheme {
                    HeistLobbyAndResultPanel(
                        uiState = uiState,
                        ready = ready,
                        usingHands = usingHands,
                        realWallsActive = roomEstimate.realMeshCount > 0,
                        hasPermissions = permissions.first && permissions.second,
                        isEmulator = engine.isEmulator,
                        muted = muted,
                        onSelectMission = { engine.selectMission(it) },
                        onSelectPreset = { engine.selectPreset(it) },
                        onRecenter = { engine.recenterCorridorNow() },
                        onStart = { engine.startMission() },
                        onNextMission = { engine.nextMission() },
                        onBackLobby = { engine.returnToLobby() },
                        onToggleCleanShot = { engine.toggleCleanShotMode() },
                        onToggleMute = { engine.toggleMute() },
                        onRequestPermissions = requestPermissionsSafely,
                    )
                }
            }
            AttachmentPanel(id = ATTACHMENT_HUD_ID) {
                PicoTheme {
                    InHeistMinimalHudPill(
                        uiState = uiState,
                        onReturnLobby = { engine.returnToLobby() },
                    )
                }
            }
        },
    )
}

/**
 * Fixed-footprint (`730dp × 426dp`) nearsighted-friendly frosted-glass briefing & trophy panel.
 * Constant outer dimensions completely eliminate PICO AttachmentPanel BufferQueue surface rebuilds,
 * with tight balanced padding and zero empty bottom void!
 */
@Composable
private fun HeistLobbyAndResultPanel(
    uiState: HeistUiState,
    ready: Boolean,
    usingHands: Boolean,
    realWallsActive: Boolean,
    hasPermissions: Boolean,
    isEmulator: Boolean,
    muted: Boolean,
    onSelectMission: (Int) -> Unit,
    onSelectPreset: (CorridorPreset) -> Unit,
    onRecenter: () -> Unit,
    onStart: () -> Unit,
    onNextMission: () -> Unit,
    onBackLobby: () -> Unit,
    onToggleCleanShot: () -> Unit,
    onToggleMute: () -> Unit,
    onRequestPermissions: () -> Unit,
) {
    val shape = RoundedCornerShape(30.dp)
    Box(
        modifier = Modifier
            .width(730.dp)
            .height(426.dp)
            .clip(shape)
            .backgroundMaterial(true, Material.Thin)
            .background(PanelObsidian, shape)
            .border(1.5.dp, SubtleBorder, shape)
            .padding(horizontal = 26.dp, vertical = 22.dp),
    ) {
        if (uiState.phase == HeistPhase.VICTORY) {
            VictoryScoreboardContent(
                uiState = uiState,
                onReplay = onStart,
                onNextMission = onNextMission,
                onBackLobby = onBackLobby,
            )
        } else {
            LobbyBriefingContent(
                uiState = uiState,
                ready = ready,
                usingHands = usingHands,
                realWallsActive = realWallsActive,
                hasPermissions = hasPermissions,
                isEmulator = isEmulator,
                muted = muted,
                onSelectMission = onSelectMission,
                onSelectPreset = onSelectPreset,
                onRecenter = onRecenter,
                onStart = onStart,
                onToggleCleanShot = onToggleCleanShot,
                onToggleMute = onToggleMute,
                onRequestPermissions = onRequestPermissions,
            )
        }
    }
}

@Composable
private fun LobbyBriefingContent(
    uiState: HeistUiState,
    ready: Boolean,
    usingHands: Boolean,
    realWallsActive: Boolean,
    hasPermissions: Boolean,
    isEmulator: Boolean,
    muted: Boolean,
    onSelectMission: (Int) -> Unit,
    onSelectPreset: (CorridorPreset) -> Unit,
    onRecenter: () -> Unit,
    onStart: () -> Unit,
    onToggleCleanShot: () -> Unit,
    onToggleMute: () -> Unit,
    onRequestPermissions: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Header: Title + Live Hardware Status Pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "🎄 圣诞大盗：激光潜行",
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                )
                Text(
                    text = "真人走动躲激光 → 伸手进对面金环偷礼盒 → 红警折返脚下雪花阵",
                    fontSize = 18.sp,
                    color = TextSecondary,
                )
            }
            val needsPerm = !isEmulator && !hasPermissions && ready
            if (needsPerm) {
                SpatialGlassChip(
                    text = "开启空间权限",
                    selected = true,
                    accent = GoldAccent,
                    modifier = Modifier.width(154.dp).height(44.dp),
                    onClick = onRequestPermissions,
                )
            } else {
                val badgeText = when {
                    !ready -> "加载中…"
                    realWallsActive && usingHands -> "实墙 + 双手"
                    realWallsActive -> "实墙贴合"
                    usingHands -> "裸手追踪"
                    else -> "头部追踪"
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (uiState.totalZeroTouchMissions > 0) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0x3DFFD35A))
                                .border(1.dp, GoldAccent, RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = "零触碰 ${uiState.totalZeroTouchMissions}/5",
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
                        Text(text = badgeText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = EmeraldGlow)
                    }
                }
            }
        }

        // Row 1: 5 Handcrafted Missions
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "选择关卡 · 第 ${uiState.missionId} 关「${uiState.missionTitleZh}」",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = GoldAccent,
                )
                Text(
                    text = "★".repeat(uiState.missionStars) + "☆".repeat(5 - uiState.missionStars),
                    fontSize = 20.sp,
                    color = GoldAccent,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LevelCatalog.missions.forEach { mission ->
                    val selected = uiState.missionId == mission.id
                    val rec = uiState.records[mission.id]
                    val label = if (rec != null) {
                        "${mission.id}·${mission.titleZh.take(2)} [${rec.bestGrade.code}]"
                    } else {
                        "${mission.id}·${mission.titleZh.take(2)}"
                    }
                    SpatialGlassChip(
                        text = label,
                        selected = selected,
                        accent = if (selected) CrimsonGlow else EmeraldGlow,
                        modifier = Modifier.weight(1f).height(54.dp),
                        onClick = { onSelectMission(mission.id) },
                    )
                }
            }
        }

        // Row 2: Room Size Preset + Re-Align Corridor
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CorridorPreset.entries.forEach { preset ->
                val selected = uiState.preset == preset
                SpatialGlassChip(
                    text = "${preset.labelZh} ${preset.sizeHintZh}",
                    selected = selected,
                    accent = GoldAccent,
                    modifier = Modifier.weight(1f).height(52.dp),
                    onClick = { onSelectPreset(preset) },
                )
            }
            SpatialGlassChip(
                text = "↻ 重置朝向",
                selected = false,
                accent = EmeraldGlow,
                modifier = Modifier.width(142.dp).height(52.dp),
                onClick = onRecenter,
            )
        }

        // Status Tip Strip
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(CardDarkGlass)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val hasSafetyAlert = uiState.bannerZh.contains("⚠️") || uiState.bannerZh.contains("不足")
            Text(
                text = when {
                    hasSafetyAlert -> uiState.bannerZh
                    uiState.cleanShotMode && uiState.phase == HeistPhase.LOBBY ->
                        "🎬 录屏纯净已开：潜行隐藏顶栏；点按脚下起点阵可随时返回大厅"
                    uiState.phase == HeistPhase.LOBBY ->
                        "⚠️ 激光亮红橙环=靠太近快躲开！钻过去把手伸进对面礼盒停 0.5s"
                    else -> uiState.bannerZh
                },
                fontSize = 18.sp,
                color = if (hasSafetyAlert) CrimsonGlow else TextPrimary,
                fontWeight = if (hasSafetyAlert) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
            )
        }

        // Bottom CTA Bar: Giant Golden Launch Button + Clean Shot / Mute / Permission
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onStart,
                modifier = Modifier
                    .weight(1.55f)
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
                contentPadding = PaddingValues(horizontal = 20.dp),
            ) {
                Text(
                    text = "🚨 开始潜行 · 点亮激光阵",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
            }

            SpatialGlassChip(
                text = if (uiState.cleanShotMode) "录屏纯净:开" else "录屏纯净:关",
                selected = uiState.cleanShotMode,
                accent = GoldAccent,
                modifier = Modifier.weight(0.75f).height(68.dp),
                onClick = onToggleCleanShot,
            )

            SpatialGlassChip(
                text = if (muted) "🔇 静音" else "🔊 音效",
                selected = !muted,
                accent = EmeraldGlow,
                modifier = Modifier.width(124.dp).height(68.dp),
                onClick = onToggleMute,
            )
        }
    }
}

@Composable
private fun VictoryScoreboardContent(
    uiState: HeistUiState,
    onReplay: () -> Unit,
    onNextMission: () -> Unit,
    onBackLobby: () -> Unit,
) {
    val grade = uiState.lastGrade ?: HeistGrade.A
    val isShadowPhantom = uiState.alarmCount == 0 && uiState.nearMissCount >= 2
    val badgeLabel = if (isShadowPhantom) "极影零触碰" else grade.badgeZh
    val gradeColor = when (grade) {
        HeistGrade.S -> GoldAccent
        HeistGrade.A -> EmeraldGlow
        HeistGrade.B -> CrimsonGlow
    }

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
                    .weight(1.3f)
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
                modifier = Modifier.weight(1.0f).height(68.dp),
                onClick = onReplay,
            )
            SpatialGlassChip(
                text = "返回选关",
                selected = false,
                accent = EmeraldGlow,
                modifier = Modifier.weight(0.8f).height(68.dp),
                onClick = onBackLobby,
            )
        }
    }
}

/**
 * Fixed-footprint (`544dp × 84dp`) diegetic overhead HUD floating above the Vault during active heist.
 * Automatically hidden when Clean Shot Mode is active so 1st-person recordings stay 100% unobstructed.
 */
@Composable
private fun InHeistMinimalHudPill(
    uiState: HeistUiState,
    onReturnLobby: () -> Unit,
) {
    val isEscape = uiState.phase == HeistPhase.ESCAPE_RED_ALERT
    val borderColor = if (isEscape) CrimsonGlow else GoldAccent
    val pillShape = RoundedCornerShape(24.dp)
    val statusText = buildString {
        append(if (uiState.alarmCount == 0) "✨ 零触碰" else "⚡ ${uiState.alarmCount}次")
        if (uiState.nearMissCount > 0) append(" · 🔥×${uiState.nearMissCount}")
    }

    Row(
        modifier = Modifier
            .width(544.dp)
            .height(84.dp)
            .clip(pillShape)
            .backgroundMaterial(true, Material.Thin)
            .background(if (isEscape) Color(0xCC330810) else PanelObsidian, pillShape)
            .border(1.8.dp, borderColor, pillShape)
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = when {
                uiState.waitingForStartPad -> "🚶 先站回脚下雪花阵"
                uiState.phase == HeistPhase.ARMING -> "🚨 别碰激光！去偷礼盒"
                uiState.phase == HeistPhase.ESCAPE_RED_ALERT -> "🚨 红警！逃回雪花阵"
                uiState.vaultCrackProgress > 0.05f -> "🔓 别松手 ${(uiState.vaultCrackProgress * 100).toInt()}%"
                else -> "躲激光→摸对面礼盒"
            },
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = if (isEscape) CrimsonGlow else GoldAccent,
            maxLines = 1,
        )

        Text(
            text = HeistGameController.formatSec(uiState.elapsedSec),
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
            maxLines = 1,
        )

        Text(
            text = statusText,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (uiState.alarmCount == 0) EmeraldGlow else CrimsonGlow,
            maxLines = 1,
        )

        Button(
            onClick = onReturnLobby,
            modifier = Modifier
                .width(86.dp)
                .height(48.dp)
                .spatialHoverEffect(SpatialHoverStyle.Highlight)
                .spatialHoverEffect { ctx ->
                    animation(hoverSpring()) {
                        scale(if (ctx.isActive) 1.06f else 1.0f)
                    }
                },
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
