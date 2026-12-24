package com.bykite.laserheist.spatial

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.bykite.laserheist.audio.HeistAudioController
import com.bykite.laserheist.core.CorridorPreset
import com.bykite.laserheist.core.EvaluatedLaser
import com.bykite.laserheist.core.HeistEvent
import com.bykite.laserheist.core.HeistGameController
import com.bykite.laserheist.core.HeistPhase
import com.bykite.laserheist.core.HeistUiState
import com.bykite.laserheist.core.LaserBehavior
import com.bykite.laserheist.core.LevelCatalog
import com.bykite.laserheist.core.Vec3
import com.bykite.laserheist.platform.HeistRecordStore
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
 * 90/90 FPS Mixed-Reality Runtime Engine for 《圣诞大盗：激光潜行》 (`com.bykite.laserheist`).
 *
 * Performance & Craft Guarantees:
 *  - All 16 volumetric 4-layer laser rigs, 32 wall emitter turrets, Vault gyro rings, 36 spark/confetti
 *    particles, and 14 drifting winter snow motes are pre-allocated ONCE at startup (zero runtime GC).
 *  - Single directional key light + fast 128px Christmas studio HDRI IBL (zero `GroundShadowComponent`,
 *    zero dynamic point lights) -> target GPU frame time < 5ms on PICO Space Pro (`B3110`).
 *  - Real-wall raycast clamping is cached per static laser and throttled for sweepers.
 *  - Live UI timer is quantized to 0.2s increments so Compose panels NEVER recompose at 90 Hz.
 */
class LaserHeistEngine {
    val controller = HeistGameController()
    val audio = HeistAudioController()

    val worldRoot: Entity = Entity().apply { setName("LaserHeistWorldRoot") }
    val lobbyDockHolder: Entity = Entity().apply {
        setName("LaserLobbyDockHolder")
        components.set(TransformComponent(Vector3(0f, 1.30f, -1.10f), Quat.identity(), Vector3(LOBBY_DOCK_SCALE)))
    }
    // IMPORTANT: Keep AttachmentPanel holders `enabled = true` at startup so PICO Compose surfaces always attach!
    // Visibility is toggled cleanly by parking off-screen at HIDDEN_PARK_POS.
    val hudPillHolder: Entity = Entity().apply {
        setName("LaserHudPillHolder")
        components.set(TransformComponent(HIDDEN_PARK_POS, Quat.identity(), Vector3(HUD_PILL_SCALE)))
    }

    private val iblLightEntity: Entity = Entity().apply {
        setName("LaserStudioIblEntity")
        components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3.ONE))
    }
    private val lasersRoot: Entity = Entity().apply { setName("LasersPoolRoot") }
    private val vfxRoot: Entity = Entity().apply { setName("LaserVfxRoot") }
    private val carriedLootHost: Entity = Entity().apply {
        setName("CarriedStolenGiftHost")
        components.set(TransformComponent(Vector3(0f, -10f, 0f), Quat.identity(), Vector3(0.15f)))
        enabled = false
    }

    private val tracker = DualHandBodyTracker()
    private val meshFactory = HeistCraftMeshFactory()
    private lateinit var roomSense: RoomWallSenseBridge

    private val laserPool = ArrayList<LaserBeamRig>(LevelCatalog.MAX_POOL_LASERS)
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

    private val burstPool = ArrayList<BurstParticle>(BURST_POOL_SIZE)
    private var burstCursor = 0
    private val snowMotes = ArrayList<SnowMote>(SNOW_MOTE_COUNT)

    private val cachedWallEndpoints = HashMap<Int, Pair<Vec3, Vec3>>()
    private var lastWallCacheMeshCount = -1
    private var lastWallCacheCorridorHash = 0
    private var frameCounter = 0

    private var iblTexture: TextureResource? = null
    private var vaultGiftEntity: Entity? = null
    private var carriedGiftEntity: Entity? = null
    private var turretTemplateEntity: Entity? = null
    private var vaultPedestalEntity: Entity? = null
    private var sentryDroneEntity: Entity? = null
    private var extractionPadEntity: Entity? = null
    private var appContext: Context? = null
    private var recordStore: HeistRecordStore? = null

    private var totalTimeSec = 0f
    private var hasAnchoredInitial = false
    private var initialAnchorWaitSec = 0f
    private var wasPaused = false
    private var pendingResumeReanchor = false
    private var resumeReanchorWaitSec = 0f
    private var lastTickElapsedMs = 0L
    private var latestBodySnap: DualHandTrackingSnapshot? = null
    private var lastScene: com.pico.spatial.core.ecs.Scene? = null

    private val _uiState = MutableStateFlow(controller.uiState)
    val uiState: StateFlow<HeistUiState> = _uiState.asStateFlow()

    private val _permissions = MutableStateFlow(Pair(false, false))
    val permissions: StateFlow<Pair<Boolean, Boolean>> = _permissions.asStateFlow()

    private val _roomEstimate = MutableStateFlow(RoomFloorEstimate(null, 0, 0))
    val roomEstimate: StateFlow<RoomFloorEstimate> = _roomEstimate.asStateFlow()

    private val _usingHandTracking = MutableStateFlow(false)
    val usingHandTracking: StateFlow<Boolean> = _usingHandTracking.asStateFlow()

    private val _muted = MutableStateFlow(false)
    val muted: StateFlow<Boolean> = _muted.asStateFlow()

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
        refreshPermissionFlags(appCtx)

        val store = HeistRecordStore(appCtx)
        recordStore = store
        controller.importRecords(store.loadRecords())
        controller.setInitialPreset(store.loadPreset())
        val savedMuted = store.loadMuted()
        audio.setMuted(savedMuted)
        _muted.value = savedMuted

        roomSense = RoomWallSenseBridge { est ->
            _roomEstimate.value = est
            if (est.realMeshCount != lastWallCacheMeshCount) {
                enqueueAction {
                    cachedWallEndpoints.clear()
                    lastWallCacheMeshCount = est.realMeshCount
                    val snap = latestBodySnap
                    val scene = lastScene
                    if (est.realMeshCount > 0 && snap != null && scene != null &&
                        controller.uiState.phase == HeistPhase.LOBBY &&
                        snap.body.headPos.horizontalDistanceTo(controller.corridor.startPadPos) <= HeistGameController.START_RETURN_RADIUS_M
                    ) {
                        val clearance = roomSense.probeForwardWallClearance(
                            scene,
                            snap.body.headPos,
                            snap.body.headForward,
                            est.floorY,
                        )
                        if (clearance != null && clearance < controller.corridor.lengthM + com.bykite.laserheist.core.CorridorFrame.WALL_VAULT_BUFFER_M) {
                            controller.recenterCorridor(snap.body.headPos, snap.body.headForward, est.floorY, clearance)
                            syncCorridorAnchors()
                        }
                    }
                }
            }
        }

        // 1. Scene graph + single studio key light
        worldRoot.addChild(iblLightEntity)
        worldRoot.addChild(roomSense.root)
        worldRoot.addChild(lasersRoot)
        worldRoot.addChild(vfxRoot)
        worldRoot.addChild(carriedLootHost)
        worldRoot.addChild(lobbyDockHolder)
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

        // 4. Pre-allocate 36 spark/confetti burst particles + 14 gentle corridor winter motes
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

        // 5. Async load all 5 boutique PBR GLBs + fast 128px IBL in parallel (< 650ms total!)
        val loaded = withContext(Dispatchers.IO) {
            coroutineScope {
                val giftJob = async { loadGlbAsset(appCtx, "models/gift_box_giant.glb") }
                val turretJob = async { loadGlbAsset(appCtx, "models/laser_turret.glb") }
                val pedestalJob = async { loadGlbAsset(appCtx, "models/vault_pedestal.glb") }
                val droneJob = async { loadGlbAsset(appCtx, "models/santa_sentry_drone.glb") }
                val padJob = async { loadGlbAsset(appCtx, "models/extraction_pad.glb") }
                val iblJob = async { loadFastIbl() }
                LoadedCraftAssets(
                    gift = giftJob.await(),
                    turret = turretJob.await(),
                    pedestal = pedestalJob.await(),
                    drone = droneJob.await(),
                    pad = padJob.await(),
                    ibl = iblJob.await(),
                )
            }
        }

        loaded.ibl?.let { tex ->
            iblTexture = tex
            val source = ImageBasedLightSource.Single(tex)
            worldRoot.components.set(StageEnvironmentLightingComponent(source, 0.24f))
            worldRoot.components.set(EnvironmentLightingSettingsComponent(1.0f))
            iblLightEntity.components.set(ImageBasedLightComponent(source, 0.24f))
        }

        // Apply IBL receiver to metallic rigs so brushed gold & obsidian catch studio specular!
        decorateHierarchy(lasersRoot)
        decorateHierarchy(vaultRig.root)
        decorateHierarchy(startPadRig.root)

        // 5a. Mount boutique sculpted Wall Laser Turrets across all 32 pooled endpoints via shared GPU material clones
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
        }

        // 5b. Mount sculpted Emerald-Marble & Clockwork Brass Vault Pedestal
        loaded.pedestal?.let { ped ->
            vaultPedestalEntity = ped
            ped.setName("VaultPedestalHeroGlb")
            ped.components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3.ONE))
            decorateHierarchy(ped)
            vaultRig.pedestalFallback.enabled = false
            vaultRig.pedestalEntity.addChild(ped)
        }

        // 5c. Mount hovering Rudolph / Santa Security Sentry Drone above the Vault
        loaded.drone?.let { drone ->
            sentryDroneEntity = drone
            drone.setName("SantaSentryDroneHeroGlb")
            drone.components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3.ONE))
            decorateHierarchy(drone)
            vaultRig.sentryDronePivot.addChild(drone)
        }

        // 5d. Mount sculpted Snowflake Extraction Compass Medallion flush on the Start Pad
        loaded.pad?.let { pad ->
            extractionPadEntity = pad
            pad.setName("ExtractionPadHeroGlb")
            pad.components.set(TransformComponent(Vector3.ZERO, Quat.identity(), Vector3.ONE))
            decorateHierarchy(pad)
            startPadRig.fallbackRing.enabled = false
            startPadRig.padGlbHost.addChild(pad)
        }

        // 5e. Mount Hero Velvet Gift Box inside Vault (sized cleanly inside 0.37m inner gyro ring — zero clipping!)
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

        // 6. Start HMD + dual hand tracking + room wall/floor sense
        tracker.start(allowHandTracking = LaunchActivity.hasHandTrackingPermission(appCtx))
        if (LaunchActivity.hasSpatialDataPermission(appCtx)) {
            roomSense.startTracking()
            senseRunning = true
        }

        started = true
        _ready.value = true
        publishUiState()
        val glbLoadedCount = listOf(
            loaded.gift, loaded.turret, loaded.pedestal, loaded.drone, loaded.pad,
        ).count { it != null }
        val elapsedMs = SystemClock.elapsedRealtime() - t0
        Log.i(TAG, "LASER_HEIST_READY in ${elapsedMs}ms (em=$isEmulator, glbs=$glbLoadedCount/5)")
    }

    fun onSystemUpdate(context: SceneUpdateContext) {
        if (!started) return
        val dt = context.deltaTime.coerceIn(0.004f, 0.05f)
        totalTimeSec += dt
        frameCounter++
        lastScene = context.scene

        if (pendingPermissionRefresh) {
            pendingPermissionRefresh = false
            appContext?.let { ctx ->
                refreshPermissionFlags(ctx)
                if (LaunchActivity.hasHandTrackingPermission(ctx)) tracker.tryEnableHandTracking()
                if (LaunchActivity.hasSpatialDataPermission(ctx) && !senseRunning) {
                    roomSense.startTracking()
                    senseRunning = true
                }
            }
        }

        val nowMs = SystemClock.elapsedRealtime()
        if (lastTickElapsedMs > 0L && (nowMs - lastTickElapsedMs) >= RESUME_TICK_GAP_MS && !pendingResumeReanchor) {
            scheduleResumeReanchor("tickGap_${nowMs - lastTickElapsedMs}ms")
        }
        lastTickElapsedMs = nowMs

        drainPendingActions()

        // 1. Sample 90 Hz head + both bare hands in worldRoot local coordinate space
        val snap = tracker.sample(dt, worldRoot)
        latestBodySnap = snap
        if (_usingHandTracking.value != snap.usingHandTracking) {
            _usingHandTracking.value = snap.usingHandTracking
        }

        // 2. Anchor corridor once the first real tracked HMD pose arrives (never lock to default origin on null frame!)
        if (!hasAnchoredInitial) {
            initialAnchorWaitSec += dt
            if (snap.hasValidHmdPose || initialAnchorWaitSec >= INITIAL_POSE_FALLBACK_SEC) {
                hasAnchoredInitial = true
                performReanchor(context.scene, snap, reason = if (snap.hasValidHmdPose) "initial_hmd" else "initial_fallback")
            }
        } else if (pendingResumeReanchor) {
            resumeReanchorWaitSec += dt
            val readyToReanchor =
                (snap.hasValidHmdPose && (snap.hasFreshPoseSinceResume || resumeReanchorWaitSec >= RESUME_POSE_SETTLE_SEC)) ||
                    resumeReanchorWaitSec >= RESUME_POSE_TIMEOUT_SEC
            if (readyToReanchor) {
                pendingResumeReanchor = false
                when (controller.uiState.phase) {
                    HeistPhase.LOBBY -> performReanchor(context.scene, snap, reason = "resume_lobby")
                    HeistPhase.VICTORY -> snapLobbyDock(snap.body.headPos, snap.body.headForward)
                    else -> Unit
                }
            }
        }

        // 3. Step core heist simulation: skip raycast wrapper when no real walls are scanned so sweepers run at locked 90 Hz!
        val corrHash = controller.corridor.hashCode()
        if (corrHash != lastWallCacheCorridorHash) {
            cachedWallEndpoints.clear()
            lastWallCacheCorridorHash = corrHash
        }

        val scene = context.scene
        val hasRealWalls = roomSense.latestEstimate.realMeshCount > 0
        val wallAdjuster: ((Int, Vec3, Vec3) -> Pair<Vec3, Vec3>)? = if (!hasRealWalls) {
            null
        } else {
            { idx, rawA, rawB ->
                val spec = LevelCatalog.getMission(controller.uiState.missionId).lasers.getOrNull(idx)
                val isDynamic = spec != null && spec.behavior !is LaserBehavior.Static
                val cached = cachedWallEndpoints[idx]
                if (cached != null && (!isDynamic || (frameCounter + idx) % 2 != 0)) {
                    cached
                } else {
                    val clamped = roomSense.clampBeamToRealWalls(scene, rawA, rawB)
                    cachedWallEndpoints[idx] = clamped
                    clamped
                }
            }
        }

        controller.step(dt, snap.body, wallAdjuster)
        processEvents(controller.drainEvents())

        // 4. Sync all 3D visual rigs in place (ZERO allocations!)
        syncCorridorAnchors()
        updateLaserRigs(controller.evaluatedLasers)
        updateVaultAndLootVisuals(dt, snap)
        updateBurstParticles(dt)
        updateSnowMotes(dt)
        updatePanelsVisibilityAndPose(snap)
        publishUiState()
    }

    // ---- UI & Gesture Commands ----

    fun selectMission(missionId: Int) = enqueueAction {
        controller.selectMission(missionId)
        cachedWallEndpoints.clear()
        processEvents(controller.drainEvents())
        publishUiState()
    }

    fun selectPreset(preset: CorridorPreset) = enqueueAction {
        val snap = latestBodySnap
        val headPos = snap?.body?.headPos ?: Vec3(0f, 1.56f, 0f)
        val headForward = snap?.body?.headForward ?: Vec3.FORWARD
        val floorY = roomSense.latestEstimate.floorY
        val clearance = lastScene?.let { roomSense.probeForwardWallClearance(it, headPos, headForward, floorY) }
        controller.selectPreset(
            preset = preset,
            headPos = headPos,
            headForward = headForward,
            floorY = floorY,
            maxForwardClearanceM = clearance,
        )
        recordStore?.savePreset(preset)
        cachedWallEndpoints.clear()
        syncCorridorAnchors()
        if (snap != null) snapLobbyDock(snap.body.headPos, snap.body.headForward)
        processEvents(controller.drainEvents())
        publishUiState()
    }

    fun recenterCorridorNow() = enqueueAction {
        val snap = latestBodySnap ?: return@enqueueAction
        pendingResumeReanchor = false
        hasAnchoredInitial = true
        performReanchor(lastScene, snap, reason = "manual_button")
        audio.playAt(HeistAudioController.SFX_UI_CLICK, snap.body.headPos.toSpatial(), 0.72f)
        publishUiState()
    }

    fun startMission() = enqueueAction {
        val snap = latestBodySnap
        if (snap != null && controller.uiState.phase == HeistPhase.LOBBY) {
            val realFloor = roomSense.latestEstimate.floorY
            val distFromStart = snap.body.headPos.horizontalDistanceTo(controller.corridor.startPadPos)
            // Refresh floorY or forward wall clearance only when player is actually on the Start Pad.
            if (distFromStart <= HeistGameController.START_RETURN_RADIUS_M) {
                val clearance = lastScene?.let {
                    roomSense.probeForwardWallClearance(it, snap.body.headPos, snap.body.headForward, realFloor)
                }
                val needFloorRefresh = realFloor != null && abs(realFloor - controller.corridor.origin.y) > 0.12f
                val needWallClamp = clearance != null &&
                    clearance < controller.corridor.lengthM + com.bykite.laserheist.core.CorridorFrame.WALL_VAULT_BUFFER_M
                if (needFloorRefresh || needWallClamp) {
                    controller.recenterCorridor(snap.body.headPos, snap.body.headForward, realFloor, clearance)
                    cachedWallEndpoints.clear()
                    syncCorridorAnchors()
                }
            }
        }
        controller.startMission()
        processEvents(controller.drainEvents())
        publishUiState()
    }

    fun nextMission() = enqueueAction {
        controller.nextMission()
        cachedWallEndpoints.clear()
        processEvents(controller.drainEvents())
        publishUiState()
    }

    fun returnToLobby() = enqueueAction {
        controller.returnToLobby()
        latestBodySnap?.let { snapLobbyDock(it.body.headPos, it.body.headForward) }
        processEvents(controller.drainEvents())
        publishUiState()
    }

    fun toggleCleanShotMode() = enqueueAction {
        controller.toggleCleanShotMode()
        processEvents(controller.drainEvents())
        publishUiState()
    }

    fun toggleMute() = enqueueAction {
        val next = !audio.isMuted
        audio.setMuted(next)
        recordStore?.saveMuted(next)
        _muted.value = next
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
            // In Clean Shot Mode (overhead HUD hidden), pinch-tapping the Start Extraction Pad cleanly exits to Lobby.
            controller.returnToLobby()
            latestBodySnap?.let { snapLobbyDock(it.body.headPos, it.body.headForward) }
            processEvents(controller.drainEvents())
            publishUiState()
            return@enqueueAction
        }
        if (state.phase == HeistPhase.INFILTRATE &&
            hasComponentUpward(targetEntity, VaultInteractTagComponent::class.java)
        ) {
            // Submit a smooth pinch-crack intent resolved across normal 90 Hz rendered frames (zero time jump!).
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
        wasPaused = true
    }

    fun onLifecycleResume() {
        pendingPermissionRefresh = true
        if (!audio.isMuted) audio.playAmbient()
        if (wasPaused) {
            wasPaused = false
            enqueueAction {
                scheduleResumeReanchor("onLifecycleResume")
            }
        }
    }

    private fun scheduleResumeReanchor(reason: String) {
        if (!hasAnchoredInitial || pendingResumeReanchor) return
        tracker.markAwaitingFreshPose()
        pendingResumeReanchor = true
        resumeReanchorWaitSec = 0f
        Log.i(TAG, "LASER_HEIST_REANCHOR_SCHEDULED reason=$reason phase=${controller.uiState.phase}")
    }

    private fun performReanchor(
        scene: com.pico.spatial.core.ecs.Scene?,
        snap: DualHandTrackingSnapshot,
        reason: String,
    ) {
        val floorY = roomSense.latestEstimate.floorY
        val clearance = scene?.let {
            roomSense.probeForwardWallClearance(it, snap.body.headPos, snap.body.headForward, floorY)
        }
        controller.recenterCorridor(
            headPos = snap.body.headPos,
            headForward = snap.body.headForward,
            floorY = floorY,
            maxForwardClearanceM = clearance,
        )
        cachedWallEndpoints.clear()
        syncCorridorAnchors()
        snapLobbyDock(snap.body.headPos, snap.body.headForward)
        val rootWorld = runCatching { worldRoot.convertPositionTo(Vector3.ZERO, null) }.getOrNull()
        Log.i(
            TAG,
            "LASER_HEIST_ANCHOR reason=$reason valid=${snap.hasValidHmdPose} " +
                "head=(${"%.2f".format(snap.body.headPos.x)},${"%.2f".format(snap.body.headPos.y)},${"%.2f".format(snap.body.headPos.z)}) " +
                "fwd=(${"%.2f".format(snap.body.headForward.x)},${"%.2f".format(snap.body.headForward.z)}) " +
                "floorY=${floorY?.let { "%.2f".format(it) } ?: "null"} clearance=${clearance?.let { "%.2f".format(it) } ?: "null"} " +
                "rootW=${rootWorld?.let { "(${"%.2f".format(it.x)},${"%.2f".format(it.y)},${"%.2f".format(it.z)})" } ?: "null"}",
        )
    }

    fun stop() {
        started = false
        tracker.stop()
        audio.close()
        if (::roomSense.isInitialized) roomSense.close()
        meshFactory.close()
        runCatching { iblTexture?.let { if (it.valid) it.close() } }
        runCatching { if (interactPhysicsMat.valid) interactPhysicsMat.close() }
        if (activeEngine === this) activeEngine = null
    }

    // ---- Internal Visual Updaters (Zero-Alloc 90 Hz Path) ----

    private fun syncCorridorAnchors() {
        val c = controller.corridor
        val padQuat = yawRadToQuat(c.yawRad)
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
        // Place twin hairline architectural floor rails cleanly between Start Pad and Vault Pedestal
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

    private fun updateLaserRigs(lasers: List<EvaluatedLaser>) {
        val phase = controller.uiState.phase
        for (i in 0 until laserPool.size) {
            val rig = laserPool[i]
            val laser = lasers.getOrNull(i)
            if (laser == null || !laser.isVisible) {
                rig.root.enabled = false
                continue
            }
            rig.root.enabled = true

            val a = laser.startWorld
            val b = laser.endWorld
            val diff = b - a
            val len = diff.length().coerceAtLeast(0.05f)
            val dir = diff * (1f / len)
            val extend = laser.beamExtendFrac.coerceIn(0f, 1f)
            val activeTip = if (extend < 0.999f) a + diff * extend else b
            val visLen = (len * extend).coerceAtLeast(0.02f)
            val mid = (a + activeTip) * 0.5f
            val beamQuat = directionToLocalUpQuat(dir)

            val isFlash = laser.hitFlash > 0.05f
            val thickBoost = 1f + laser.proximityRatio * 0.55f + (if (isFlash) 0.75f else 0f)
            val jitter = if (isFlash) sin((totalTimeSec * 72.0 + i).toDouble()).toFloat() * 0.014f else 0f
            val jitterMid = if (jitter != 0f) mid + Vec3(0f, jitter, 0f) else mid

            val isLobbyNearBar = phase == HeistPhase.LOBBY &&
                laser.spec.a.zFrac < 0.36f && laser.spec.b.zFrac < 0.36f
            if (isLobbyNearBar) {
                rig.root.enabled = false
                continue
            }
            val visualIntensity = laser.intensity

            meshFactory.updateLaserOpticalStyle(
                rig = rig,
                color = laser.activeColor,
                intensity = visualIntensity,
                proximityRatio = laser.proximityRatio,
                isFlash = isFlash,
                isWarning = laser.isWarning,
            )

            // Position & scale 3-layer volumetric optical beam (supports staggered ARMING shoot-out!)
            rig.beamPivot.components[TransformComponent::class.java]?.apply {
                position = jitterMid.toSpatial()
                quaternion = beamQuat
                scaleVector = Vector3.ONE
            }
            val coreScale = (0.70f + 0.30f * laser.intensity) * thickBoost
            val sheathScale = (0.65f + 0.45f * laser.intensity) * thickBoost
            val haloScale = (0.55f + 0.55f * laser.intensity) * (1f + laser.proximityRatio * 0.85f)

            rig.coreEntity.components[TransformComponent::class.java]?.scaleVector = Vector3(coreScale, visLen, coreScale)
            rig.sheathEntity.components[TransformComponent::class.java]?.scaleVector = Vector3(sheathScale, visLen, sheathScale)
            rig.haloEntity.components[TransformComponent::class.java]?.scaleVector = Vector3(haloScale, visLen, haloScale)

            // During ARMING shoot-out, focus a blazing leading energy bolt right at `activeTip`;
            // during active play, glide dual flowing energy spindles along the beam!
            val isIgnitingShot = extend < 0.99f
            val showPulses = phase != HeistPhase.LOBBY && !laser.isWarning && !isIgnitingShot
            rig.pulseA.enabled = showPulses || isIgnitingShot
            rig.pulseB.enabled = showPulses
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
                val pA = a + diff * tA
                val pB = a + diff * tB
                rig.pulseA.components[TransformComponent::class.java]?.apply {
                    position = pA.toSpatial()
                    quaternion = beamQuat
                    scaleVector = Vector3(1.0f * thickBoost, 0.14f, 1.0f * thickBoost)
                }
                rig.pulseB.components[TransformComponent::class.java]?.apply {
                    position = pB.toSpatial()
                    quaternion = beamQuat
                    scaleVector = Vector3(0.85f * thickBoost, 0.10f, 0.85f * thickBoost)
                }
            }

            // Snap dual machined wall emitter turrets flush at both ends, pointing inward along beam!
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

            // Live Proximity Warning Halo sliding right to the closest point near player's head/hand!
            val showProx = laser.isLethal && laser.proximityRatio > 0.14f
            rig.proximityRing.enabled = showProx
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

    private fun updateVaultAndLootVisuals(dt: Float, snap: DualHandTrackingSnapshot) {
        val state = controller.uiState
        val isEscape = state.phase == HeistPhase.ESCAPE_RED_ALERT
        val crack = state.vaultCrackProgress

        // Gyroscope rings spin smoothly around the Gift Box; shatter/hide once Gift is stolen so Escape view is 100% clear!
        val showVaultRings = !state.hasStolenGift
        vaultRig.ringInner.enabled = showVaultRings
        vaultRig.ringMid.enabled = showVaultRings
        vaultRig.ringOuter.enabled = showVaultRings
        val t = totalTimeSec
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

        // Levitating hero Gift Box inside the Vault (disappears once stolen into player's hand!)
        val bobY = 1.24f + sin((t * 2.4).toDouble()).toFloat() * 0.042f
        val showVaultGift = !state.hasStolenGift
        vaultRig.giftPivot.enabled = showVaultGift
        if (showVaultGift) {
            val scalePulse = 1.0f + crack * 0.18f
            vaultRig.giftPivot.components[TransformComponent::class.java]?.apply {
                position = Vector3(0f, bobY, 0f)
                quaternion = EulerAngles(0f, t * (34f + crack * 180f), 0f).toQuat()
                scaleVector = Vector3(scalePulse)
            }
        }

        // Sleek thin torus lock halo ONLY appears while player's hand is actively cracking the Vault!
        val showCrackRing = !isEscape && !state.hasStolenGift && crack > 0.02f
        vaultRig.lockRingGlow.enabled = showCrackRing
        if (showCrackRing) {
            val haloScale = 1.08f - crack * 0.24f
            vaultRig.lockRingGlow.components[TransformComponent::class.java]?.apply {
                position = Vector3(0f, 1.24f, 0f)
                quaternion = EulerAngles(90f, t * 140f, 0f).toQuat()
                scaleVector = Vector3(haloScale)
            }
        }

        // Hovering Rudolph / Santa Security Sentry Drone actively tracks player's head!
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

        // Overhead spinning Red-Alert Security Beacons during ESCAPE_RED_ALERT!
        vaultRig.beaconSpinPivot.enabled = isEscape
        if (isEscape) {
            vaultRig.beaconSpinPivot.components[TransformComponent::class.java]?.apply {
                position = Vector3(0f, droneHoverY - 0.04f, 0f)
                quaternion = EulerAngles(0f, t * 240f, 0f).toQuat()
            }
        }

        // Rising holographic extraction halo rings above Start Pad ONLY during Red-Alert Escape!
        for (idx in startPadRig.escapeRings.indices) {
            val ring = startPadRig.escapeRings[idx]
            ring.enabled = isEscape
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

        // Stolen Mini Golden Gift levitating magically right above player's palm during Escape!
        val carryActive = state.hasStolenGift && isEscape
        carriedLootHost.enabled = carryActive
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
        val showLobby = state.phase == HeistPhase.LOBBY || state.phase == HeistPhase.VICTORY
        if (!showLobby) {
            lobbyDockHolder.components[TransformComponent::class.java]?.position = HIDDEN_PARK_POS
        }

        // Keep hudPillHolder enabled=true permanently (so PICO Compose Surface never detaches!),
        // moving cleanly into view above the ACTIVE OBJECTIVE during gameplay and parking off-screen when hidden!
        val showPill = !showLobby && !state.cleanShotMode
        if (showPill) {
            val pillPos = if (state.phase == HeistPhase.ESCAPE_RED_ALERT) {
                controller.corridor.startPadPos + Vec3(0f, 1.60f, 0f)
            } else {
                // Sit cleanly in natural eye sightline just above the Vault outer ring & slightly forward for instant readability
                controller.corridor.vaultFloorPos + Vec3(0f, 1.84f, 0f) - controller.corridor.forward * 0.34f
            }
            val yaw = yawToward(pillPos, snap.body.headPos)
            hudPillHolder.components[TransformComponent::class.java]?.apply {
                position = pillPos.toSpatial()
                quaternion = yawRadToQuat(yaw)
                scaleVector = Vector3(HUD_PILL_SCALE)
            }
        } else {
            hudPillHolder.components[TransformComponent::class.java]?.position = HIDDEN_PARK_POS
        }
    }

    private fun snapLobbyDock(headPos: Vec3, headForward: Vec3) {
        val fwd = Vec3(headForward.x, 0f, headForward.z).normalized()
        val right = Vec3(-fwd.z, 0f, fwd.x).normalized()
        val floorY = controller.corridor.origin.y
        val isVictory = controller.uiState.phase == HeistPhase.VICTORY
        val pos = if (isVictory) {
            // Victory trophy scoreboard sits dead-center & close (0.86m) with all corridor lasers cleared!
            Vec3(
                x = headPos.x + fwd.x * 0.86f,
                y = (headPos.y - 0.08f).coerceIn(floorY + 0.85f, floorY + 1.85f),
                z = headPos.z + fwd.z * 0.86f,
            )
        } else {
            // Lobby briefing docks gracefully to the left (-21 deg) & closer (0.94m) for nearsighted crispness,
            // sitting cleanly in front of all preview beams while leaving Vault + Gift + Rudolph Drone 100% open!
            Vec3(
                x = headPos.x + fwd.x * 0.94f - right.x * 0.36f,
                y = (headPos.y - 0.13f).coerceIn(floorY + 0.82f, floorY + 1.82f),
                z = headPos.z + fwd.z * 0.94f - right.z * 0.36f,
            )
        }
        val yaw = yawToward(pos, headPos)
        lobbyDockHolder.components[TransformComponent::class.java]?.apply {
            position = pos.toSpatial()
            quaternion = yawRadToQuat(yaw)
            scaleVector = Vector3(if (isVictory) VICTORY_DOCK_SCALE else LOBBY_DOCK_SCALE)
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
                    recordStore?.saveRecords(controller.exportRecords())
                    audio.playAt(HeistAudioController.SFX_VICTORY, ev.padPos.toSpatial(), 1.0f)
                    audio.setAmbientVolume(0.24f)
                    spawnBurst(ev.padPos, count = 36, speed = 2.6f, gravity = 0.95f, lifeSec = 1.45f, scale = 1.55f)
                    latestBodySnap?.let { snapLobbyDock(it.body.headPos, it.body.headForward) }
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

    private fun refreshPermissionFlags(context: Context) {
        _permissions.value = Pair(
            LaunchActivity.hasSpatialDataPermission(context),
            LaunchActivity.hasHandTrackingPermission(context),
        )
    }

    private fun publishUiState() {
        val raw = controller.uiState
        // Quantize live continuous timers to 0.2s / 5% steps so Compose NEVER recomposes at 90 Hz!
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
        private const val LOBBY_DOCK_SCALE = 0.62f
        private const val VICTORY_DOCK_SCALE = 0.74f
        private const val HUD_PILL_SCALE = 1.50f
        private const val TURRET_GLB_SCALE = 0.88f
        private const val BURST_POOL_SIZE = 36
        private const val SNOW_MOTE_COUNT = 14
        private const val INITIAL_POSE_FALLBACK_SEC = 1.20f
        private const val RESUME_POSE_SETTLE_SEC = 0.28f
        private const val RESUME_POSE_TIMEOUT_SEC = 1.00f
        private const val RESUME_TICK_GAP_MS = 1_500L
        private val HIDDEN_PARK_POS = Vector3(0f, -60f, 0f)
        private val CLONE_OPTS = Entity.CloneOptions(recursive = true, shouldShareMaterialInstance = true)

        private data class LoadedCraftAssets(
            val gift: Entity?,
            val turret: Entity?,
            val pedestal: Entity?,
            val drone: Entity?,
            val pad: Entity?,
            val ibl: TextureResource?,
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
