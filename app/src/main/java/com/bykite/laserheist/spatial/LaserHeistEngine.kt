package com.bykite.laserheist.spatial

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.bykite.laserheist.audio.HeistAudioController
import com.bykite.laserheist.core.CorridorFrame
import com.bykite.laserheist.core.EvaluatedLaser
import com.bykite.laserheist.core.HeistEvent
import com.bykite.laserheist.core.HeistGameController
import com.bykite.laserheist.core.HeistPhase
import com.bykite.laserheist.core.HeistUiState
import com.bykite.laserheist.core.LevelCatalog
import com.bykite.laserheist.core.Vec3
import com.bykite.laserheist.platform.HeistSessionBridge
import com.bykite.laserheist.platform.LaunchActivity
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.EnvironmentLightingSettingsComponent
import com.pico.spatial.core.ecs.ImageBasedLightComponent
import com.pico.spatial.core.ecs.ImageBasedLightReceiverComponent
import com.pico.spatial.core.ecs.ImageBasedLightSource
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.ModelFormat
import com.pico.spatial.core.ecs.SceneUpdateContext
import com.pico.spatial.core.ecs.StageEnvironmentLightingComponent
import com.pico.spatial.core.ecs.System
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.ImageBasedLightingGenerationOption
import com.pico.spatial.core.ecs.resource.ImageBasedLightingSampleQuality
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.resource.TextureColorSpace
import com.pico.spatial.core.ecs.resource.TextureEncoding
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.simulation.CollisionFilter
import com.pico.spatial.core.ecs.simulation.CollisionGroup
import com.pico.spatial.core.ecs.simulation.CollisionResponseMode
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.core.platform.SpatialBuild
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 90/90 FPS Full-Immersion Stage Runtime Engine for 《圣诞大盗：激光潜行》 (`com.bykite.laserheist`).
 *
 * Architecture & Stability Guarantees:
 *  - Launched ONLY when the player starts a heist from the Mixed-Reality Passthrough Lobby Window.
 *  - Anchors the 360° Christmas Midnight Vault Hall **EXACTLY ONCE** onto the real room floor on the
 *    first tracked HMD pose, then auto-starts the mission — NEVER re-anchoring on head turns, plane updates,
 *    or frame hitches! Re-alignment happens ONLY if the player explicitly taps "↻ 重置".
 *  - Batched 7-entity Vault Hall + dirty-checked static corridor/laser transforms + 12 snow motes +
 *    targeted IBL receivers + zero MeshTracking collider rebuilds -> buttery 90 FPS on PICO Space Pro.
 */
class LaserHeistEngine {
    val controller = HeistGameController()
    val audio = HeistAudioController()

    val worldRoot: Entity = Entity().apply { setName("LaserHeistWorldRoot") }

    // IMPORTANT: Keep AttachmentPanel holders `enabled = true` permanently so PICO Compose surfaces stay bound;
    // visibility is controlled cleanly by parking off-screen at HIDDEN_PARK_POS.
    val victoryDockHolder: Entity = Entity().apply {
        setName("LaserVictoryDockHolder")
        components.set(TransformComponent(HIDDEN_PARK_POS, Quat.identity(), Vector3(HIDDEN_PANEL_SCALE)))
    }
    val hudPillHolder: Entity = Entity().apply {
        setName("LaserHudPillHolder")
        components.set(TransformComponent(HIDDEN_PARK_POS, Quat.identity(), Vector3(HIDDEN_PANEL_SCALE)))
    }

    /** Wired by `LaserHeistImmersionStage` to call `nav.closeStage()` cleanly back to Passthrough Lobby. */
    @Volatile
    var onRequestExitToLobby: (() -> Unit)? = null

    private val iblLightEntity: Entity = Entity().apply {
        setName("LaserStudioIblEntity")
        components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3.ONE))
    }
    private val lasersRoot: Entity = Entity().apply {
        setName("LasersPoolRoot")
        enabled = false
    }
    private val vfxRoot: Entity = Entity().apply {
        setName("LaserVfxRoot")
        enabled = false
    }
    private val carriedLootHost: Entity = Entity().apply {
        setName("CarriedStolenGiftHost")
        components.set(TransformComponent(Vector3(0f, -10f, 0f), Quat.identity(), Vector3(0.15f)))
        enabled = false
    }

    private val tracker = DualHandBodyTracker()
    private val meshFactory = HeistCraftMeshFactory()
    private val vaultEnvironment = ChristmasVaultEnvironment(meshFactory)
    private lateinit var roomSense: RoomWallSenseBridge

    private val laserPool = ArrayList<LaserBeamRig>(LevelCatalog.MAX_POOL_LASERS)
    private val laserTransformCache = Array(LevelCatalog.MAX_POOL_LASERS) { LaserTransformCache() }
    private lateinit var vaultRig: VaultRig
    private lateinit var startPadRig: StartPadRig

    private val interactPhysicsMat = PhysicsMaterialResource(0.4f, 0.4f, 0.2f).apply { toGlobal() }

    private data class BurstParticle(
        val entity: ModelEntity,
        var active: Boolean = false,
        var ageSec: Float = 0f,
        var lifeSec: Float = 0.8f,
        var pos: Vec3 = Vec3.ZERO,
        var vel: Vec3 = Vec3.ZERO,
        var baseScale: Float = 1f,
        var gravity: Float = 1.6f,
    )

    private data class SnowMote(
        val entity: ModelEntity,
        var u: Float,
        var yM: Float,
        var zFrac: Float,
        val fallSpeed: Float,
        val driftSeed: Float,
    )

    private class LaserTransformCache {
        var valid = false
        var startX = 0f; var startY = 0f; var startZ = 0f
        var endX = 0f; var endY = 0f; var endZ = 0f
        var extend = 0f
        var coreScale = 0f; var sheathScale = 0f; var haloScale = 0f
        var isFlash = false

        fun matches(
            a: Vec3,
            b: Vec3,
            ext: Float,
            cs: Float,
            ss: Float,
            hs: Float,
            flash: Boolean,
        ): Boolean {
            if (!valid || flash || isFlash != flash) return false
            return abs(startX - a.x) < 1e-4f && abs(startY - a.y) < 1e-4f && abs(startZ - a.z) < 1e-4f &&
                abs(endX - b.x) < 1e-4f && abs(endY - b.y) < 1e-4f && abs(endZ - b.z) < 1e-4f &&
                abs(extend - ext) < 1e-3f &&
                abs(coreScale - cs) < 2e-3f && abs(sheathScale - ss) < 2e-3f && abs(haloScale - hs) < 2e-3f
        }

        fun store(a: Vec3, b: Vec3, ext: Float, cs: Float, ss: Float, hs: Float, flash: Boolean) {
            valid = true
            startX = a.x; startY = a.y; startZ = a.z
            endX = b.x; endY = b.y; endZ = b.z
            extend = ext
            coreScale = cs; sheathScale = ss; haloScale = hs
            isFlash = flash
        }
    }

    private val burstPool = ArrayList<BurstParticle>(BURST_POOL_SIZE)
    private var burstCursor = 0
    private val snowMotes = ArrayList<SnowMote>(SNOW_MOTE_COUNT)

    private var iblTexture: TextureResource? = null
    private var vaultGiftEntity: Entity? = null
    private var carriedGiftEntity: Entity? = null
    private var turretTemplateEntity: Entity? = null
    private var vaultPedestalEntity: Entity? = null
    private var sentryDroneEntity: Entity? = null
    private var extractionPadEntity: Entity? = null
    private var appContext: Context? = null

    private var totalTimeSec = 0f
    private var hasAnchoredInitial = false
    private var initialAnchorWaitSec = 0f
    private var lastSyncedCorridor: CorridorFrame? = null
    private var latestBodySnap: DualHandTrackingSnapshot? = null

    private val _uiState = MutableStateFlow(controller.uiState)
    val uiState: StateFlow<HeistUiState> = _uiState.asStateFlow()

    private val _usingHandTracking = MutableStateFlow(false)
    val usingHandTracking: StateFlow<Boolean> = _usingHandTracking.asStateFlow()

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    val isEmulator: Boolean by lazy {
        if (!SpatialBuild.isSpatialPlatform()) return@lazy false
        Build.FINGERPRINT.contains("emulator") || Build.PRODUCT.contains("emulator")
    }

    @Volatile
    private var started = false

    @Volatile
    private var senseRunning = false

    @Volatile
    private var pendingPermissionRefresh = false

    private val actionLock = Any()
    private val pendingActions = ArrayDeque<() -> Unit>()

    init {
        activeEngine = this
    }

    suspend fun prepareAndStart(context: Context) {
        if (started) return
        val t0 = SystemClock.elapsedRealtime()
        val appCtx = context.applicationContext
        appContext = appCtx
        HeistSessionBridge.ensureLoaded(appCtx)
        HeistSessionBridge.setInStage(true)

        // Hydrate mission, preset, clean-shot, mute, and saved records selected in the Passthrough Lobby
        val cfg = HeistSessionBridge.config.value
        controller.importRecords(cfg.records)
        controller.setInitialPreset(cfg.preset)
        controller.selectMission(cfg.missionId)
        if (cfg.cleanShotMode != controller.uiState.cleanShotMode) {
            controller.toggleCleanShotMode()
        }
        controller.drainEvents()
        audio.setMuted(cfg.muted)

        // Floor-only sensing (enableMeshTracking = false): NEVER re-anchors corridor on updates!
        roomSense = RoomWallSenseBridge { est ->
            // Floor estimate is captured ONCE at initial anchor (never drags or spins the scene!)
            Log.v(TAG, "Plane floor estimate: ${est.floorY} (planes=${est.realPlaneCount})")
        }

        // Start tracking early so real HMD pose + floorY are already warmed up before first frame!
        tracker.start(allowHandTracking = LaunchActivity.hasHandTrackingPermission(appCtx))
        if (LaunchActivity.hasSpatialDataPermission(appCtx)) {
            roomSense.startTracking(enableMeshTracking = false)
            senseRunning = true
        }

        // 1. Scene graph (kept hidden until initial world anchor locks in on first real HMD frame)
        vaultEnvironment.root.enabled = false
        worldRoot.addChild(iblLightEntity)
        worldRoot.addChild(vaultEnvironment.root)
        worldRoot.addChild(roomSense.root)
        worldRoot.addChild(lasersRoot)
        worldRoot.addChild(vfxRoot)
        worldRoot.addChild(carriedLootHost)
        worldRoot.addChild(victoryDockHolder)
        worldRoot.addChild(hudPillHolder)

        worldRoot.addChild(
            Entity().apply {
                setName("LaserWarmKeyLight")
                components.set(
                    TransformComponent(
                        Vector3(0.5f, 3.2f, 2.0f),
                        EulerAngles(-46f, -16f, 0f).toQuat(),
                        Vector3.ONE,
                    ),
                )
                components.set(DirectionalLightComponent(Color4(1.0f, 0.96f, 0.90f, 1f), 540f))
            },
        )

        // 2. Pre-allocate 16 volumetric 4-layer laser rigs
        for (i in 0 until LevelCatalog.MAX_POOL_LASERS) {
            val rig = meshFactory.createLaserRig(i)
            rig.root.enabled = false
            lasersRoot.addChild(rig.root)
            laserPool.add(rig)
        }

        // 3. Build Santa's Golden Gyroscope Vault + Start Extraction Pad
        vaultRig = meshFactory.createVaultRig().also { rig ->
            rig.root.enabled = false
            rig.giftPivot.components.set(VaultInteractTagComponent())
            rig.giftPivot.components.set(InteractableComponent())
            rig.giftPivot.components.set(
                CollisionComponent(
                    collisionShape = listOf(ShapeResource.createBox(Vector3(0.56f, 0.56f, 0.56f))),
                    physicsMaterial = interactPhysicsMat,
                    collisionResponseMode = CollisionResponseMode.TRIGGER_LITE,
                    collisionFilter = CollisionFilter(
                        group = CollisionGroup(GROUP_INTERACTION),
                        mask = CollisionGroup(GROUP_INTERACTION),
                    ),
                ),
            )
            worldRoot.addChild(rig.root)
        }

        startPadRig = meshFactory.createStartPadRig().also { rig ->
            rig.root.enabled = false
            rig.root.components.set(StartPadInteractTagComponent())
            rig.root.components.set(InteractableComponent())
            rig.root.components.set(
                CollisionComponent(
                    collisionShape = listOf(ShapeResource.createBox(Vector3(0.90f, 0.36f, 0.90f))),
                    physicsMaterial = interactPhysicsMat,
                    collisionResponseMode = CollisionResponseMode.TRIGGER_LITE,
                    collisionFilter = CollisionFilter(
                        group = CollisionGroup(GROUP_INTERACTION),
                        mask = CollisionGroup(GROUP_INTERACTION),
                    ),
                ),
            )
            worldRoot.addChild(rig.root)
        }

        // 4. Pre-allocate 36 spark/confetti burst particles + 12 lightweight winter snow motes
        val sparkMats = listOf(
            meshFactory.sparkWhiteMat,
            meshFactory.sparkGoldMat,
            meshFactory.sparkCrimsonMat,
            meshFactory.sparkEmeraldMat,
        )
        for (i in 0 until BURST_POOL_SIZE) {
            val orb = ModelEntity(meshFactory.sparkSphereMesh, sparkMats[i % sparkMats.size]).apply {
                setName("LaserBurstOrb_$i")
                components.set(TransformComponent(Vector3(0f, -10f, 0f), Quat.identity(), Vector3.ONE))
                enabled = false
            }
            vfxRoot.addChild(orb)
            burstPool.add(BurstParticle(entity = orb))
        }

        val rng = Random(20261224)
        for (i in 0 until SNOW_MOTE_COUNT) {
            val mote = ModelEntity(meshFactory.snowMoteMesh, meshFactory.snowMoteMat).apply {
                setName("SnowMote_$i")
                components.set(TransformComponent(Vector3(0f, -10f, 0f), Quat.identity(), Vector3.ONE))
            }
            vfxRoot.addChild(mote)
            snowMotes.add(
                SnowMote(
                    entity = mote,
                    u = rng.nextFloat() * 1.7f - 0.85f,
                    yM = 0.25f + rng.nextFloat() * 1.95f,
                    zFrac = 0.08f + rng.nextFloat() * 0.88f,
                    fallSpeed = 0.14f + rng.nextFloat() * 0.16f,
                    driftSeed = rng.nextFloat() * 6.28f,
                ),
            )
        }

        // 5. Async load GLBs + bake pure-CPU procedural sky/floor/carpet bitmaps in parallel off UI thread
        val loaded = withContext(Dispatchers.IO) {
            coroutineScope {
                val giftJob = async { loadGlbAsset(appCtx, "models/gift_box_giant.glb") }
                val turretJob = async { loadGlbAsset(appCtx, "models/laser_turret.glb") }
                val pedestalJob = async { loadGlbAsset(appCtx, "models/vault_pedestal.glb") }
                val droneJob = async { loadGlbAsset(appCtx, "models/santa_sentry_drone.glb") }
                val padJob = async { loadGlbAsset(appCtx, "models/extraction_pad.glb") }
                val bmpJob = async(Dispatchers.Default) { vaultEnvironment.prepareBitmaps() }
                LoadedCraftAssets(
                    gift = giftJob.await(),
                    turret = turretJob.await(),
                    pedestal = pedestalJob.await(),
                    drone = droneJob.await(),
                    pad = padJob.await(),
                    bitmaps = bmpJob.await(),
                )
            }
        }

        // 6. Upload native GPU IBL & batched environment meshes strictly on the UI thread!
        loadFastIbl()?.let { tex ->
            iblTexture = tex
            val source = ImageBasedLightSource.Single(tex)
            worldRoot.components.set(StageEnvironmentLightingComponent(source, 0.24f))
            worldRoot.components.set(EnvironmentLightingSettingsComponent(1.0f))
            iblLightEntity.components.set(ImageBasedLightComponent(source, 0.24f))
        }

        vaultEnvironment.uploadPreparedResourcesOnUiThread(
            prepared = loaded.bitmaps,
            corridor = controller.corridor,
            attachIbl = { decorateHierarchy(it) },
        )

        // Targeted IBL ONLY on metallic PBR rigs (never on Unlit laser beams, skybox, floor, or snow!)
        decorateHierarchy(vaultRig.root)
        decorateHierarchy(startPadRig.root)

        // 6a. Mount boutique sculpted Wall Laser Turrets across all 32 pooled endpoints via shared GPU material clones
        loaded.turret?.let { turretTpl ->
            turretTemplateEntity = turretTpl
            decorateHierarchy(turretTpl)
            for (i in 0 until laserPool.size) {
                val rig = laserPool[i]
                rig.emitterStartFallback.enabled = false
                rig.emitterEndFallback.enabled = false
                turretTpl.clone(CLONE_OPTS)?.let { cloneA ->
                    cloneA.setName("TurretGlbStart_$i")
                    cloneA.components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3(TURRET_GLB_SCALE)))
                    decorateHierarchy(cloneA)
                    rig.emitterStart.addChild(cloneA)
                }
                turretTpl.clone(CLONE_OPTS)?.let { cloneB ->
                    cloneB.setName("TurretGlbEnd_$i")
                    cloneB.components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3(TURRET_GLB_SCALE)))
                    decorateHierarchy(cloneB)
                    rig.emitterEnd.addChild(cloneB)
                }
            }
        } ?: run {
            for (rig in laserPool) {
                decorateHierarchy(rig.emitterStartFallback)
                decorateHierarchy(rig.emitterEndFallback)
            }
        }

        // 6b. Mount sculpted Emerald-Marble & Clockwork Brass Vault Pedestal
        loaded.pedestal?.let { ped ->
            vaultPedestalEntity = ped
            ped.setName("VaultPedestalHeroGlb")
            ped.components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3.ONE))
            decorateHierarchy(ped)
            vaultRig.pedestalFallback.enabled = false
            vaultRig.pedestalEntity.addChild(ped)
        }

        // 6c. Mount hovering Rudolph / Santa Security Sentry Drone above the Vault
        loaded.drone?.let { drone ->
            sentryDroneEntity = drone
            drone.setName("SantaSentryDroneHeroGlb")
            drone.components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3.ONE))
            decorateHierarchy(drone)
            vaultRig.sentryDronePivot.addChild(drone)
        }

        // 6d. Mount sculpted Snowflake Extraction Compass Medallion flush on the Start Pad
        loaded.pad?.let { pad ->
            extractionPadEntity = pad
            pad.setName("ExtractionPadHeroGlb")
            pad.components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3.ONE))
            decorateHierarchy(pad)
            startPadRig.fallbackRing.enabled = false
            startPadRig.padGlbHost.addChild(pad)
        }

        // 6e. Mount Hero Velvet Gift Box inside Vault
        loaded.gift?.let { giftTemplate ->
            giftTemplate.setName("VaultGiftHeroGlb")
            giftTemplate.components.set(
                TransformComponent(Vector3(0f, -0.17f, 0f), Quat.identity(), Vector3(0.36f)),
            )
            decorateHierarchy(giftTemplate)
            vaultRig.giftPivot.addChild(giftTemplate)
            vaultGiftEntity = giftTemplate

            giftTemplate.clone(CLONE_OPTS)?.let { carriedClone ->
                carriedClone.setName("CarriedMiniGiftGlb")
                carriedClone.components.set(
                    TransformComponent(Vector3(0f, -0.05f, 0f), Quat.identity(), Vector3(0.40f)),
                )
                decorateHierarchy(carriedClone)
                val halo = ModelEntity(meshFactory.proximityHaloMesh, meshFactory.goldPadMat).apply {
                    components.set(TransformComponent(Vector3(0f, 0.02f, 0f), Quat.identity(), Vector3(1.1f)))
                }
                carriedLootHost.addChild(carriedClone)
                carriedLootHost.addChild(halo)
                carriedGiftEntity = carriedClone
            }
        }

        started = true
        _ready.value = true
        publishUiState()
        val glbLoadedCount = listOf(
            loaded.gift, loaded.turret, loaded.pedestal, loaded.drone, loaded.pad,
        ).count { it != null }
        val elapsedMs = SystemClock.elapsedRealtime() - t0
        Log.i(TAG, "LASER_HEIST_STAGE_READY in ${elapsedMs}ms (em=$isEmulator, glbs=$glbLoadedCount/5, mission=${cfg.missionId})")
    }

    fun onSystemUpdate(context: SceneUpdateContext) {
        if (!started) return
        val dt = context.deltaTime.coerceIn(0.004f, 0.05f)
        totalTimeSec += dt

        if (pendingPermissionRefresh) {
            pendingPermissionRefresh = false
            appContext?.let { ctx ->
                if (LaunchActivity.hasHandTrackingPermission(ctx)) tracker.tryEnableHandTracking()
                if (LaunchActivity.hasSpatialDataPermission(ctx) && !senseRunning) {
                    roomSense.startTracking(enableMeshTracking = false)
                    senseRunning = true
                }
            }
        }

        drainPendingActions()

        // 1. Sample 90 Hz head + both bare hands in worldRoot local coordinate space
        val snap = tracker.sample(dt, worldRoot)
        latestBodySnap = snap
        if (_usingHandTracking.value != snap.usingHandTracking) {
            _usingHandTracking.value = snap.usingHandTracking
        }

        // 2. Lock the entire Midnight Vault Hall ONCE to the player's real starting spot, then auto-start heist!
        if (!hasAnchoredInitial) {
            initialAnchorWaitSec += dt
            if (snap.hasValidHmdPose || initialAnchorWaitSec >= INITIAL_POSE_FALLBACK_SEC) {
                hasAnchoredInitial = true
                performAnchorAndStart(
                    snap = snap,
                    reason = if (snap.hasValidHmdPose) "initial_stage_hmd" else "initial_stage_fallback",
                )
            } else {
                return
            }
        }

        // 3. Step core heist simulation (100% world-locked; NEVER follows the player's head!)
        controller.step(dt, snap.body, wallAdjuster = null)
        processEvents(controller.drainEvents())

        // 4. Sync 3D visuals (dirty-checked static anchors & laser beams -> minimal JNI overhead!)
        syncCorridorAnchors(force = false)
        vaultEnvironment.updateAtmosphere(totalTimeSec, controller.uiState.phase)
        updateLaserRigs(controller.evaluatedLasers)
        updateVaultAndLootVisuals(snap)
        updateBurstParticles(dt)
        updateSnowMotes(dt)
        updatePanelsVisibilityAndPose(snap)
        publishUiState()
    }

    // ---- In-Stage UI & Gesture Commands ----

    fun recenterAndRestartMission() = enqueueAction {
        val snap = latestBodySnap ?: return@enqueueAction
        hasAnchoredInitial = true
        performAnchorAndStart(snap, reason = "manual_recenter")
        audio.playAt(HeistAudioController.SFX_UI_CLICK, snap.body.headPos.toSpatial(), 0.72f)
        publishUiState()
    }

    fun replayMission() = enqueueAction {
        invalidateLaserCache()
        controller.startMission()
        processEvents(controller.drainEvents())
        publishUiState()
    }

    fun nextMission() = enqueueAction {
        invalidateLaserCache()
        controller.nextMission()
        HeistSessionBridge.syncFromStage(controller.uiState.missionId, controller.exportRecords())
        processEvents(controller.drainEvents())
        publishUiState()
    }

    fun handleSpatialTap(targetEntity: Entity?) = enqueueAction {
        if (targetEntity == null) return@enqueueAction
        val state = controller.uiState
        if (state.cleanShotMode &&
            (state.phase == HeistPhase.ARMING ||
                state.phase == HeistPhase.INFILTRATE ||
                state.phase == HeistPhase.ESCAPE_RED_ALERT) &&
            hasComponentUpward(targetEntity, StartPadInteractTagComponent::class.java)
        ) {
            // In Clean Shot Mode (overhead HUD hidden), pinch-tapping the Start Pad cleanly exits to Passthrough Lobby.
            onRequestExitToLobby?.invoke()
            return@enqueueAction
        }
        if (state.phase == HeistPhase.INFILTRATE &&
            hasComponentUpward(targetEntity, VaultInteractTagComponent::class.java)
        ) {
            val head = latestBodySnap?.body?.headPos ?: return@enqueueAction
            val vaultPos = controller.corridor.vaultCorePos
            if (isEmulator || head.distanceTo(vaultPos) <= HeistGameController.VAULT_PINCH_MAX_DIST_M) {
                controller.requestVaultPinchLatch(allowRemote = isEmulator)
                audio.playAt(HeistAudioController.SFX_UI_CLICK, vaultPos.toSpatial(), 0.75f)
            }
        }
    }

    fun onLifecyclePause() {
        audio.pauseAmbient()
    }

    fun onLifecycleResume() {
        pendingPermissionRefresh = true
        if (!audio.isMuted) audio.playAmbient()
    }

    private fun performAnchorAndStart(snap: DualHandTrackingSnapshot, reason: String) {
        val floorY = roomSense.latestEstimate.floorY
        controller.recenterCorridor(
            headPos = snap.body.headPos,
            headForward = snap.body.headForward,
            floorY = floorY,
            maxForwardClearanceM = null,
        )
        invalidateLaserCache()
        syncCorridorAnchors(force = true)

        vaultEnvironment.root.enabled = true
        lasersRoot.enabled = true
        vaultRig.root.enabled = true
        startPadRig.root.enabled = true
        vfxRoot.enabled = true

        controller.startMission()
        processEvents(controller.drainEvents())

        Log.i(
            TAG,
            "LASER_HEIST_WORLD_LOCKED reason=$reason valid=${snap.hasValidHmdPose} " +
                "head=(${"%.2f".format(snap.body.headPos.x)},${"%.2f".format(snap.body.headPos.y)},${"%.2f".format(snap.body.headPos.z)}) " +
                "fwd=(${"%.2f".format(snap.body.headForward.x)},${"%.2f".format(snap.body.headForward.z)}) " +
                "floorY=${floorY?.let { "%.2f".format(it) } ?: "fallback"}",
        )
    }

    fun stop() {
        started = false
        HeistSessionBridge.syncFromStage(controller.uiState.missionId, controller.exportRecords())
        HeistSessionBridge.setInStage(false)
        tracker.stop()
        audio.close()
        if (::roomSense.isInitialized) roomSense.close()
        vaultEnvironment.close()
        meshFactory.close()
        runCatching { iblTexture?.let { if (it.valid) it.close() } }
        iblTexture = null
        runCatching { if (interactPhysicsMat.valid) interactPhysicsMat.close() }
        if (activeEngine === this) activeEngine = null
    }

    // ---- Internal Visual Updaters (Zero-Alloc Dirty-Checked 90 Hz Path) ----

    private fun syncCorridorAnchors(force: Boolean) {
        val c = controller.corridor
        if (!force && c == lastSyncedCorridor) return
        lastSyncedCorridor = c

        val padQuat = yawRadToQuat(c.yawRad)
        vaultEnvironment.syncToCorridor(c, force = force)
        startPadRig.root.components[TransformComponent::class.java]?.apply {
            position = c.startPadPos.toSpatial()
            quaternion = padQuat
            scaleVector = Vector3.ONE
        }
        vaultRig.root.components[TransformComponent::class.java]?.apply {
            position = c.vaultFloorPos.toSpatial()
            quaternion = padQuat
            scaleVector = Vector3.ONE
        }
        val halfW = (c.widthM * 0.42f).coerceAtLeast(0.72f)
        val railLen = (c.lengthM - 1.18f).coerceAtLeast(0.8f)
        val railMidZ = c.lengthM * 0.5f
        val railRot = EulerAngles(90f, 0f, 0f).toQuat()
        startPadRig.floorRailLeft.components[TransformComponent::class.java]?.apply {
            position = Vector3(-halfW, 0.008f, railMidZ)
            quaternion = railRot
            scaleVector = Vector3(1f, railLen, 1f)
        }
        startPadRig.floorRailRight.components[TransformComponent::class.java]?.apply {
            position = Vector3(halfW, 0.008f, railMidZ)
            quaternion = railRot
            scaleVector = Vector3(1f, railLen, 1f)
        }
    }

    private fun invalidateLaserCache() {
        for (c in laserTransformCache) c.valid = false
    }

    private fun updateLaserRigs(lasers: List<EvaluatedLaser>) {
        val phase = controller.uiState.phase
        for (i in 0 until laserPool.size) {
            val rig = laserPool[i]
            val cache = laserTransformCache[i]
            val laser = lasers.getOrNull(i)
            if (laser == null || !laser.isVisible) {
                if (rig.root.selfEnabled) {
                    rig.root.enabled = false
                    cache.valid = false
                }
                continue
            }
            if (!rig.root.selfEnabled) {
                rig.root.enabled = true
                cache.valid = false
            }

            val a = laser.startWorld
            val b = laser.endWorld
            val diff = b - a
            val len = diff.length().coerceAtLeast(0.05f)
            val dir = diff * (1f / len)
            val extend = laser.beamExtendFrac.coerceIn(0f, 1f)
            val activeTip = if (extend < 0.999f) a + diff * extend else b
            val visLen = (len * extend).coerceAtLeast(0.02f)
            val beamQuat = directionToLocalUpQuat(dir)

            val isFlash = laser.hitFlash > 0.05f
            val thickBoost = 1f + laser.proximityRatio * 0.55f + (if (isFlash) 0.75f else 0f)

            meshFactory.updateLaserOpticalStyle(
                rig = rig,
                color = laser.activeColor,
                intensity = laser.intensity,
                proximityRatio = laser.proximityRatio,
                isFlash = isFlash,
                isWarning = laser.isWarning,
            )

            val coreScale = (0.70f + 0.30f * laser.intensity) * thickBoost
            val sheathScale = (0.65f + 0.45f * laser.intensity) * thickBoost
            val haloScale = (0.55f + 0.55f * laser.intensity) * (1f + laser.proximityRatio * 0.85f)

            // Dirty-check beam & wall turrets: static lasers skip all 6 JNI TransformComponent writes!
            if (!cache.matches(a, b, extend, coreScale, sheathScale, haloScale, isFlash)) {
                val mid = (a + activeTip) * 0.5f
                val jitter = if (isFlash) sin((totalTimeSec * 72.0 + i).toDouble()).toFloat() * 0.014f else 0f
                val jitterMid = if (jitter != 0f) mid + Vec3(0f, jitter, 0f) else mid

                rig.beamPivot.components[TransformComponent::class.java]?.apply {
                    position = jitterMid.toSpatial()
                    quaternion = beamQuat
                    scaleVector = Vector3.ONE
                }
                rig.coreEntity.components[TransformComponent::class.java]?.scaleVector = Vector3(coreScale, visLen, coreScale)
                rig.sheathEntity.components[TransformComponent::class.java]?.scaleVector = Vector3(sheathScale, visLen, sheathScale)
                rig.haloEntity.components[TransformComponent::class.java]?.scaleVector = Vector3(haloScale, visLen, haloScale)

                rig.emitterStart.components[TransformComponent::class.java]?.apply {
                    position = a.toSpatial()
                    quaternion = beamQuat
                    scaleVector = Vector3.ONE
                }
                rig.emitterEnd.components[TransformComponent::class.java]?.apply {
                    position = b.toSpatial()
                    quaternion = directionToLocalUpQuat(-dir)
                    scaleVector = Vector3.ONE
                }
                cache.store(a, b, extend, coreScale, sheathScale, haloScale, isFlash)
            }

            // Flowing energy spindles along active beams (or blazing ignition tip during ARMING)
            val isIgnitingShot = extend < 0.99f
            val showPulses = !laser.isWarning && !isIgnitingShot
            val pulseAOn = showPulses || isIgnitingShot
            if (rig.pulseA.selfEnabled != pulseAOn) rig.pulseA.enabled = pulseAOn
            if (rig.pulseB.selfEnabled != showPulses) rig.pulseB.enabled = showPulses
            if (isIgnitingShot) {
                rig.pulseA.components[TransformComponent::class.java]?.apply {
                    position = activeTip.toSpatial()
                    quaternion = beamQuat
                    scaleVector = Vector3(1.55f, 0.14f, 1.55f)
                }
            } else if (showPulses) {
                val speed = if (phase == HeistPhase.ESCAPE_RED_ALERT) 0.92f else 0.54f
                val tA = ((totalTimeSec * speed + i * 0.37f) % 1f)
                val tB = ((1f - (totalTimeSec * speed * 0.82f + i * 0.61f) % 1f) + 1f) % 1f
                rig.pulseA.components[TransformComponent::class.java]?.apply {
                    position = (a + diff * tA).toSpatial()
                    quaternion = beamQuat
                    scaleVector = Vector3(1.0f * thickBoost, 0.14f, 1.0f * thickBoost)
                }
                rig.pulseB.components[TransformComponent::class.java]?.apply {
                    position = (a + diff * tB).toSpatial()
                    quaternion = beamQuat
                    scaleVector = Vector3(0.85f * thickBoost, 0.10f, 0.85f * thickBoost)
                }
            }

            // Live Proximity Warning Halo sliding right to the closest point near player's head/hand!
            val showProx = laser.isLethal && laser.proximityRatio > 0.14f
            if (rig.proximityRing.selfEnabled != showProx) rig.proximityRing.enabled = showProx
            if (showProx) {
                val pulse = 1.0f + 0.24f * sin((totalTimeSec * (12.0 + laser.proximityRatio * 18.0)).toDouble()).toFloat()
                val ringScale = (0.72f + laser.proximityRatio * 0.85f) * pulse
                rig.proximityRing.components[TransformComponent::class.java]?.apply {
                    position = laser.closestBeamPoint.toSpatial()
                    quaternion = beamQuat
                    scaleVector = Vector3(ringScale, ringScale, ringScale)
                }
            }
        }
    }

    private fun updateVaultAndLootVisuals(snap: DualHandTrackingSnapshot) {
        val state = controller.uiState
        val isEscape = state.phase == HeistPhase.ESCAPE_RED_ALERT
        val crack = state.vaultCrackProgress
        val t = totalTimeSec

        val showVaultRings = !state.hasStolenGift
        if (vaultRig.ringInner.selfEnabled != showVaultRings) {
            vaultRig.ringInner.enabled = showVaultRings
            vaultRig.ringMid.enabled = showVaultRings
            vaultRig.ringOuter.enabled = showVaultRings
        }
        if (showVaultRings) {
            val spinSpeed = 1f + crack * 5.2f
            val flareScale = 1f + crack * 0.28f
            vaultRig.ringInner.components[TransformComponent::class.java]?.apply {
                quaternion = EulerAngles(t * 46f * spinSpeed, t * 70f * spinSpeed, 22f).toQuat()
                scaleVector = Vector3(flareScale)
            }
            vaultRig.ringMid.components[TransformComponent::class.java]?.apply {
                quaternion = EulerAngles(-t * 34f * spinSpeed + 45f, t * 50f * spinSpeed, -30f).toQuat()
                scaleVector = Vector3(flareScale)
            }
            vaultRig.ringOuter.components[TransformComponent::class.java]?.apply {
                quaternion = EulerAngles(18f, -t * 30f * spinSpeed, t * 42f * spinSpeed).toQuat()
                scaleVector = Vector3(flareScale)
            }
        }

        val showVaultGift = !state.hasStolenGift
        if (vaultRig.giftPivot.selfEnabled != showVaultGift) vaultRig.giftPivot.enabled = showVaultGift
        if (showVaultGift) {
            val bobY = 1.24f + sin((t * 2.4).toDouble()).toFloat() * 0.042f
            val scalePulse = 1.0f + crack * 0.18f
            vaultRig.giftPivot.components[TransformComponent::class.java]?.apply {
                position = Vector3(0f, bobY, 0f)
                quaternion = EulerAngles(0f, t * (34f + crack * 180f), 0f).toQuat()
                scaleVector = Vector3(scalePulse)
            }
        }

        val showCrackRing = !isEscape && !state.hasStolenGift && crack > 0.02f
        if (vaultRig.lockRingGlow.selfEnabled != showCrackRing) vaultRig.lockRingGlow.enabled = showCrackRing
        if (showCrackRing) {
            val haloScale = 1.08f - crack * 0.24f
            vaultRig.lockRingGlow.components[TransformComponent::class.java]?.apply {
                position = Vector3(0f, 1.24f, 0f)
                quaternion = EulerAngles(90f, t * 140f, 0f).toQuat()
                scaleVector = Vector3(haloScale)
            }
        }

        // Hovering Rudolph / Santa Security Sentry Drone tracks player's head
        val droneHoverY = 1.98f + sin((t * 2.1).toDouble()).toFloat() * 0.035f
        val droneWorldPos = controller.corridor.vaultFloorPos + Vec3(0f, droneHoverY, 0f)
        val headPos = snap.body.headPos
        val worldYawToPlayer = yawToward(droneWorldPos, headPos)
        val dx = headPos.x - droneWorldPos.x
        val dz = headPos.z - droneWorldPos.z
        val horizDist = kotlin.math.sqrt((dx * dx + dz * dz).toDouble()).coerceAtLeast(0.25)
        val pitchDownDeg = Math.toDegrees(kotlin.math.atan2((droneWorldPos.y - headPos.y).toDouble(), horizDist))
            .toFloat()
            .coerceIn(-16f, 34f)
        val localYawDeg = Math.toDegrees((worldYawToPlayer - controller.corridor.yawRad).toDouble()).toFloat()

        vaultRig.sentryDronePivot.components[TransformComponent::class.java]?.apply {
            position = Vector3(0f, droneHoverY, 0f)
            quaternion = when {
                isEscape -> {
                    val alertSweep = sin((t * 6.4).toDouble()).toFloat()
                    EulerAngles(pitchDownDeg + 8f, localYawDeg + alertSweep * 42f, alertSweep * 14f).toQuat()
                }
                state.phase == HeistPhase.VICTORY -> {
                    EulerAngles(-6f, t * 75f, 8f).toQuat()
                }
                else -> {
                    val sway = sin((t * 1.4).toDouble()).toFloat() * 4f
                    EulerAngles(pitchDownDeg, localYawDeg, sway).toQuat()
                }
            }
        }

        if (vaultRig.beaconSpinPivot.selfEnabled != isEscape) vaultRig.beaconSpinPivot.enabled = isEscape
        if (isEscape) {
            vaultRig.beaconSpinPivot.components[TransformComponent::class.java]?.apply {
                position = Vector3(0f, droneHoverY - 0.04f, 0f)
                quaternion = EulerAngles(0f, t * 240f, 0f).toQuat()
            }
        }

        for (idx in startPadRig.escapeRings.indices) {
            val ring = startPadRig.escapeRings[idx]
            if (ring.selfEnabled != isEscape) ring.enabled = isEscape
            if (isEscape) {
                val cycle = ((t * 0.72f + idx / 3.0f) % 1.0f)
                val ringY = 0.06f + cycle * 1.48f
                val ringScale = 1.04f - cycle * 0.22f
                ring.components[TransformComponent::class.java]?.apply {
                    position = Vector3(0f, ringY, 0f)
                    scaleVector = Vector3(ringScale, 1f, ringScale)
                }
            }
        }

        val carryActive = state.hasStolenGift && isEscape
        if (carriedLootHost.selfEnabled != carryActive) carriedLootHost.enabled = carryActive
        if (carryActive) {
            val bob = sin((t * 5.2).toDouble()).toFloat() * 0.014f
            carriedLootHost.components[TransformComponent::class.java]?.apply {
                position = (snap.lootCarryPos + Vec3(0f, bob, 0f)).toSpatial()
                quaternion = EulerAngles(0f, t * 95f, 0f).toQuat()
                scaleVector = Vector3(0.22f)
            }
        }
    }

    private fun updateBurstParticles(dt: Float) {
        for (p in burstPool) {
            if (!p.active) continue
            p.ageSec += dt
            if (p.ageSec >= p.lifeSec) {
                p.active = false
                p.entity.enabled = false
                continue
            }
            p.vel = Vec3(p.vel.x * 0.96f, p.vel.y - p.gravity * dt, p.vel.z * 0.96f)
            p.pos = p.pos + p.vel * dt
            val remain = 1f - (p.ageSec / p.lifeSec)
            val s = (p.baseScale * remain).coerceAtLeast(0.05f)
            p.entity.components[TransformComponent::class.java]?.apply {
                position = p.pos.toSpatial()
                scaleVector = Vector3(s)
            }
        }
    }

    private fun updateSnowMotes(dt: Float) {
        val c = controller.corridor
        for (m in snowMotes) {
            m.yM -= m.fallSpeed * dt
            if (m.yM < 0.12f) m.yM = 2.15f
            val swayU = m.u + sin((totalTimeSec * 0.9 + m.driftSeed).toDouble()).toFloat() * 0.08f
            val pos = c.toWorld(swayU, m.yM, m.zFrac)
            m.entity.components[TransformComponent::class.java]?.position = pos.toSpatial()
        }
    }

    private fun updatePanelsVisibilityAndPose(snap: DualHandTrackingSnapshot) {
        val state = controller.uiState
        val showVictory = state.phase == HeistPhase.VICTORY
        if (!showVictory) {
            victoryDockHolder.components[TransformComponent::class.java]?.apply {
                position = HIDDEN_PARK_POS
                scaleVector = Vector3(HIDDEN_PANEL_SCALE)
            }
        }

        val showPill = !showVictory && state.phase != HeistPhase.LOBBY && !state.cleanShotMode
        if (showPill) {
            val pillPos = if (state.phase == HeistPhase.ESCAPE_RED_ALERT) {
                controller.corridor.startPadPos + Vec3(0f, 1.62f, 0f)
            } else {
                controller.corridor.vaultFloorPos + Vec3(0f, 1.84f, 0f) - controller.corridor.forward * 0.34f
            }
            val yaw = yawToward(pillPos, snap.body.headPos)
            hudPillHolder.components[TransformComponent::class.java]?.apply {
                position = pillPos.toSpatial()
                quaternion = yawRadToQuat(yaw)
                scaleVector = Vector3(HUD_PILL_SCALE)
            }
        } else {
            hudPillHolder.components[TransformComponent::class.java]?.apply {
                position = HIDDEN_PARK_POS
                scaleVector = Vector3(HIDDEN_PANEL_SCALE)
            }
        }
    }

    private fun snapVictoryDock(headPos: Vec3, headForward: Vec3) {
        val fwd = Vec3(headForward.x, 0f, headForward.z).normalized()
        val floorY = controller.corridor.origin.y
        val pos = Vec3(
            x = headPos.x + fwd.x * 0.88f,
            y = (headPos.y - 0.08f).coerceIn(floorY + 0.85f, floorY + 1.85f),
            z = headPos.z + fwd.z * 0.88f,
        )
        val yaw = yawToward(pos, headPos)
        victoryDockHolder.components[TransformComponent::class.java]?.apply {
            position = pos.toSpatial()
            quaternion = yawRadToQuat(yaw)
            scaleVector = Vector3(VICTORY_DOCK_SCALE)
        }
    }

    private fun processEvents(events: List<HeistEvent>) {
        for (ev in events) {
            when (ev) {
                is HeistEvent.LaserIgnite -> {
                    audio.playAt(HeistAudioController.SFX_LASER_IGNITE, ev.centerPos.toSpatial(), 0.92f)
                    audio.setAmbientVolume(0.32f)
                }
                is HeistEvent.ProximityBuzz -> {
                    audio.playAt(
                        HeistAudioController.SFX_PROXIMITY,
                        ev.pos.toSpatial(),
                        (0.45f + ev.ratio * 0.45f).coerceIn(0.4f, 0.92f),
                    )
                }
                is HeistEvent.LaserTripped -> {
                    audio.playAt(HeistAudioController.SFX_ALARM_ZAP, ev.pos.toSpatial(), 1.0f)
                    spawnBurst(ev.pos, count = 16, speed = 2.1f, gravity = 2.4f, lifeSec = 0.65f, scale = 1.25f)
                }
                is HeistEvent.NearMiss -> {
                    audio.playNearMiss(ev.comboCount, ev.pos.toSpatial())
                    spawnBurst(ev.pos, count = 10, speed = 1.45f, gravity = 1.15f, lifeSec = 0.46f, scale = 0.92f)
                }
                is HeistEvent.VaultCrackTick -> {
                    audio.playVaultTick(ev.step, ev.vaultPos.toSpatial())
                    spawnBurst(ev.vaultPos, count = 6, speed = 1.18f, gravity = 0.65f, lifeSec = 0.36f, scale = 0.80f)
                }
                is HeistEvent.VaultUnlocked -> {
                    audio.playAt(HeistAudioController.SFX_VAULT_UNLOCK, ev.vaultPos.toSpatial(), 1.0f)
                    audio.setAmbientVolume(0.42f)
                    spawnBurst(ev.vaultPos, count = 28, speed = 2.4f, gravity = 1.1f, lifeSec = 1.15f, scale = 1.45f)
                }
                is HeistEvent.RedAlertPulse -> {
                    audio.playAt(HeistAudioController.SFX_RED_ALERT, ev.vaultPos.toSpatial(), 0.72f)
                }
                is HeistEvent.Victory -> {
                    HeistSessionBridge.syncFromStage(controller.uiState.missionId, controller.exportRecords())
                    audio.playAt(HeistAudioController.SFX_VICTORY, ev.padPos.toSpatial(), 1.0f)
                    audio.setAmbientVolume(0.24f)
                    spawnBurst(ev.padPos, count = 36, speed = 2.6f, gravity = 0.95f, lifeSec = 1.45f, scale = 1.55f)
                    latestBodySnap?.let { snapVictoryDock(it.body.headPos, it.body.headForward) }
                }
                HeistEvent.UiClick -> {
                    val pos = latestBodySnap?.body?.headPos ?: Vec3.ZERO
                    audio.playAt(HeistAudioController.SFX_UI_CLICK, pos.toSpatial(), 0.70f)
                }
            }
        }
    }

    private fun spawnBurst(
        origin: Vec3,
        count: Int,
        speed: Float,
        gravity: Float,
        lifeSec: Float,
        scale: Float,
    ) {
        val rng = Random.Default
        repeat(count) {
            val p = burstPool[burstCursor]
            burstCursor = (burstCursor + 1) % burstPool.size
            val theta = rng.nextFloat() * (2.0 * PI).toFloat()
            val elev = (rng.nextFloat() * 1.1f - 0.25f)
            val spd = speed * (0.45f + rng.nextFloat() * 0.75f)
            p.active = true
            p.ageSec = 0f
            p.lifeSec = lifeSec * (0.75f + rng.nextFloat() * 0.45f)
            p.pos = origin
            p.vel = Vec3(
                x = cos(theta.toDouble()).toFloat() * spd,
                y = elev * spd + 0.55f,
                z = sin(theta.toDouble()).toFloat() * spd,
            )
            p.gravity = gravity
            p.baseScale = scale * (0.75f + rng.nextFloat() * 0.55f)
            p.entity.components[TransformComponent::class.java]?.apply {
                position = origin.toSpatial()
                scaleVector = Vector3(p.baseScale)
            }
            p.entity.enabled = true
        }
    }

    private fun decorateHierarchy(entity: Entity) {
        if (entity.components[ModelComponent::class.java] != null) {
            entity.components.set(ImageBasedLightReceiverComponent(iblLightEntity))
        }
        for (child in entity.getChildren()) {
            decorateHierarchy(child)
        }
    }

    private suspend fun loadGlbAsset(context: Context, assetPath: String): Entity? {
        return runCatching {
            context.assets.open(assetPath).use { stream ->
                Entity.loadSuspend(stream, ModelFormat.GLTF)
            }
        }.onFailure { e ->
            Log.e(TAG, "GLB load failed ($assetPath): ${e.message}")
        }.getOrNull()
    }

    private fun loadFastIbl(): TextureResource? {
        return runCatching {
            val opt = ImageBasedLightingGenerationOption().apply {
                name = "laser_heist_ibl"
                textureEncoding = TextureEncoding.LINEAR
                colorSpace = TextureColorSpace.RAW
                desiredCubemapFaceSize = 128L
                sampleQuality = ImageBasedLightingSampleQuality.FAST
            }
            TextureResource.load("ibl/christmas_studio_1k.hdr", LoadType.FROM_ASSETS, opt).apply { toGlobal() }
        }.onFailure { Log.w(TAG, "IBL load failed: ${it.message}") }.getOrNull()
    }

    private fun <T : com.pico.spatial.core.ecs.Component> hasComponentUpward(
        entity: Entity,
        clazz: Class<T>,
    ): Boolean {
        var cur: Entity? = entity
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur.components[clazz] != null) return true
            cur = cur.getParent()
            depth++
        }
        return false
    }

    private fun enqueueAction(action: () -> Unit) {
        synchronized(actionLock) { pendingActions.addLast(action) }
    }

    private fun drainPendingActions() {
        while (true) {
            val next = synchronized(actionLock) {
                if (pendingActions.isEmpty()) null else pendingActions.removeFirst()
            } ?: break
            next()
        }
    }

    private fun publishUiState() {
        val raw = controller.uiState
        val quantized = raw.copy(
            elapsedSec = ((raw.elapsedSec * 5f).toInt()) / 5f,
            armingProgress = ((raw.armingProgress * 10f).toInt()) / 10f,
            vaultCrackProgress = ((raw.vaultCrackProgress * 10f).toInt()) / 10f,
        )
        if (_uiState.value != quantized) {
            _uiState.value = quantized
        }
    }

    companion object {
        private const val TAG = "LaserHeistEngine"
        private const val VICTORY_DOCK_SCALE = 0.74f
        private const val HUD_PILL_SCALE = 1.48f
        private const val HIDDEN_PANEL_SCALE = 0.0001f
        private const val TURRET_GLB_SCALE = 0.88f
        private const val BURST_POOL_SIZE = 36
        private const val SNOW_MOTE_COUNT = 12
        private const val INITIAL_POSE_FALLBACK_SEC = 1.10f
        private val HIDDEN_PARK_POS = Vector3(0f, -60f, 0f)
        private val CLONE_OPTS = Entity.CloneOptions(recursive = true, shouldShareMaterialInstance = true)

        private data class LoadedCraftAssets(
            val gift: Entity?,
            val turret: Entity?,
            val pedestal: Entity?,
            val drone: Entity?,
            val pad: Entity?,
            val bitmaps: ChristmasVaultEnvironment.PreparedBitmaps,
        )

        @Volatile
        internal var activeEngine: LaserHeistEngine? = null

        fun notifyPermissionsUpdated() {
            activeEngine?.pendingPermissionRefresh = true
        }

        fun onPermissionResultReceived() {
            activeEngine?.pendingPermissionRefresh = true
        }
    }
}

class LaserHeistTickSystem : System() {
    override fun update(context: SceneUpdateContext) {
        LaserHeistEngine.activeEngine?.onSystemUpdate(context)
    }
}
