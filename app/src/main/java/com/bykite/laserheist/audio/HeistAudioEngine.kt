package com.bykite.laserheist.audio

import android.os.SystemClock
import android.util.Log
import com.pico.spatial.core.ecs.AmbientAudioComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ObjectAudioComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.audio.AudioPlayerController
import com.pico.spatial.core.ecs.resource.AudioResource
import com.pico.spatial.core.math.Vector3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lifecycle-scoped non-blocking 3D spatial audio controller powered by 8 custom-mastered 48kHz WAV foley assets.
 *  - Instance-owned (zero stale global ECS `Entity` across Activity recreations).
 *  - 1 ambient bed + 7 dedicated spatial object emitters (8 total tracks, zero AudioFlinger churn).
 *  - Serializes every `AudioPlayerController` IPC call on a single IO thread with per-track overlap throttling
 *    so the 90 Hz ECS loop and Activity lifecycle callbacks NEVER stall.
 */
class HeistAudioController {
    private val sfxList = listOf(
        SFX_LASER_IGNITE,
        SFX_PROXIMITY,
        SFX_ALARM_ZAP,
        SFX_VAULT_UNLOCK,
        SFX_RED_ALERT,
        SFX_VICTORY,
        SFX_UI_CLICK,
    )

    private val audioJob = SupervisorJob()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val audioScope = CoroutineScope(Dispatchers.IO.limitedParallelism(1) + audioJob)

    private val resources = HashMap<String, AudioResource>(8)
    private var ambientController: AudioPlayerController? = null
    private val sfxEmitters = LinkedHashMap<String, Entity>(sfxList.size)
    private val sfxControllers = HashMap<String, AudioPlayerController>(sfxList.size)
    private val lastPlayMs = HashMap<String, Long>(sfxList.size)
    private val throttleLock = Any()

    @Volatile
    private var ambientPlaying = false

    @Volatile
    private var isPrepared = false

    @Volatile
    private var closed = false

    @Volatile
    var isMuted: Boolean = false
        private set

    val root: Entity = Entity().apply {
        setName("LaserHeistAudioRoot")
        components.set(AmbientAudioComponent())
        sfxList.forEachIndexed { idx, name ->
            val emitter = Entity().apply {
                setName("LaserAudioEmitter_${idx}_$name")
                components.set(ObjectAudioComponent())
                components.set(TransformComponent())
            }
            sfxEmitters[name] = emitter
            addChild(emitter)
        }
    }

    suspend fun loadAndPrepare() {
        if (isPrepared || closed) return
        withContext(Dispatchers.IO) {
            coroutineScope {
                val allNames = listOf(AMB_LASER_HUM) + sfxList
                val jobs = allNames.map { name ->
                    name to async {
                        runCatching { AudioResource.load(name = name, path = "asset://audio/$name.wav") }
                            .onFailure { Log.w(TAG, "Audio load failed ($name): ${it.message}") }
                            .getOrNull()
                    }
                }
                jobs.forEach { (name, job) ->
                    job.await()?.let { resources[name] = it }
                }
            }
            if (closed) {
                releaseLoadedResources()
                return@withContext
            }
            resources[AMB_LASER_HUM]?.let { res ->
                runCatching { ambientController = root.prepareAudio(res) }
            }
            sfxList.forEach { name ->
                val emitter = sfxEmitters[name] ?: return@forEach
                resources[name]?.let { res ->
                    runCatching { sfxControllers[name] = emitter.prepareAudio(res) }
                }
            }
        }
        if (!closed) isPrepared = true
    }

    fun playAmbient(volume: Float = 0.28f) {
        if (!isPrepared || isMuted || closed) return
        val ctrl = ambientController ?: return
        if (ambientPlaying) return
        ambientPlaying = true
        audioScope.launch {
            if (closed) return@launch
            runCatching {
                ctrl.setLoop(true)
                ctrl.setVolume(volume.coerceIn(0f, 1f))
                ctrl.play()
            }.onFailure { ambientPlaying = false }
        }
    }

    fun setAmbientVolume(volume: Float) {
        if (!isPrepared || isMuted || !ambientPlaying || closed) return
        val ctrl = ambientController ?: return
        audioScope.launch {
            if (closed) return@launch
            runCatching { ctrl.setVolume(volume.coerceIn(0f, 1f)) }
        }
    }

    fun pauseAmbient() {
        if (!ambientPlaying) return
        ambientPlaying = false
        val ctrl = ambientController ?: return
        audioScope.launch { runCatching { ctrl.pause() } }
    }

    fun stopAmbient() {
        if (!ambientPlaying) return
        ambientPlaying = false
        val ctrl = ambientController ?: return
        audioScope.launch { runCatching { ctrl.stop() } }
    }

    fun setMuted(muted: Boolean) {
        isMuted = muted
        if (muted) pauseAmbient() else playAmbient()
    }

    fun playAt(soundName: String, position: Vector3, volume: Float = 0.90f, force: Boolean = false) {
        if (!isPrepared || isMuted || closed) return
        val emitter = sfxEmitters[soundName] ?: return
        val ctrl = sfxControllers[soundName] ?: return
        if (!force && isThrottled(soundName)) return
        emitter.components[TransformComponent::class.java]?.position = position
        audioScope.launch {
            if (closed) return@launch
            runCatching {
                ctrl.setVolume(volume.coerceIn(0f, 1f))
                ctrl.stop()
                ctrl.play()
            }
        }
    }

    /** Crisp mechanical brass lock-tumbler clicks as Vault crack crosses 25% / 50% / 75%. */
    fun playVaultTick(step: Int, position: Vector3) {
        val vol = (0.62f + step.coerceIn(1, 3) * 0.11f).coerceIn(0.60f, 0.95f)
        playAt(SFX_UI_CLICK, position, volume = vol, force = true)
    }

    /** High-voltage adrenaline spark cue when player pulls off a clean Near-Miss laser graze. */
    fun playNearMiss(comboCount: Int, position: Vector3) {
        val vol = (0.58f + comboCount.coerceAtLeast(1) * 0.06f).coerceAtMost(0.90f)
        playAt(SFX_PROXIMITY, position, volume = vol, force = true)
    }

    fun close() {
        if (closed) return
        closed = true
        ambientPlaying = false
        isPrepared = false
        val amb = ambientController
        val ctrls = sfxControllers.values.toList()
        ambientController = null
        sfxControllers.clear()
        audioScope.launch {
            runCatching { amb?.stop() }
            ctrls.forEach { ctrl -> runCatching { ctrl.stop() } }
            releaseLoadedResources()
        }.invokeOnCompletion {
            audioJob.cancel()
        }
    }

    private fun releaseLoadedResources() {
        resources.values.forEach { res ->
            runCatching { if (res.valid) res.close() }
        }
        resources.clear()
    }

    private fun isThrottled(soundName: String): Boolean {
        val minIntervalMs = when (soundName) {
            SFX_PROXIMITY -> 340L
            SFX_ALARM_ZAP -> 220L
            SFX_RED_ALERT -> 750L
            SFX_UI_CLICK -> 55L
            else -> 80L
        }
        val now = SystemClock.elapsedRealtime()
        synchronized(throttleLock) {
            val prev = lastPlayMs[soundName]
            if (prev != null && (now - prev) < minIntervalMs) return true
            lastPlayMs[soundName] = now
            return false
        }
    }

    companion object {
        private const val TAG = "LaserHeistAudio"

        const val AMB_LASER_HUM = "laser_hum_loop"
        const val SFX_LASER_IGNITE = "laser_ignite"
        const val SFX_PROXIMITY = "laser_proximity"
        const val SFX_ALARM_ZAP = "laser_alarm_zap"
        const val SFX_VAULT_UNLOCK = "vault_unlock"
        const val SFX_RED_ALERT = "red_alert_siren"
        const val SFX_VICTORY = "heist_victory"
        const val SFX_UI_CLICK = "ui_click"
    }
}
