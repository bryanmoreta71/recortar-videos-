package com.recortar.videos

import android.content.ContentValues
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.ui.PlayerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.RangeSlider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    private lateinit var player: ExoPlayer
    private lateinit var overlay: CropOverlayView
    private lateinit var range: RangeSlider
    private lateinit var tTimes: TextView
    private lateinit var status: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var btnPlay: MaterialButton
    private lateinit var btnExport: MaterialButton

    private var uri: Uri? = null
    private var durationMs = 0L
    private var transformer: Transformer? = null
    private var tempFile: File? = null
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private val pick = registerForActivityResult(ActivityResultContracts.GetContent()) { u ->
        if (u != null) load(u)
    }

    // Opciones de recuadro: nombre -> null (sin recorte), 0 (libre) o ancho/alto
    private val ratios = listOf<Pair<String, Float?>>(
        "Sin recorte" to null, "Libre" to 0f, "1:1" to 1f, "9:16" to 9f / 16f,
        "16:9" to 16f / 9f, "4:5" to 4f / 5f, "4:3" to 4f / 3f
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        overlay = findViewById(R.id.overlay)
        range = findViewById(R.id.range)
        tTimes = findViewById(R.id.tTimes)
        status = findViewById(R.id.status)
        progress = findViewById(R.id.progress)
        btnPlay = findViewById(R.id.btnPlay)
        btnExport = findViewById(R.id.btnExport)

        player = ExoPlayer.Builder(this).build().apply {
            setSeekParameters(SeekParameters.EXACT)
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    btnPlay.text = if (isPlaying) "⏸" else "▶"
                }
            })
        }
        findViewById<PlayerView>(R.id.playerView).player = player

        findViewById<MaterialButton>(R.id.btnOpen).setOnClickListener { pick.launch("video/*") }
        btnPlay.setOnClickListener { togglePlay() }
        btnExport.setOnClickListener { if (transformer != null) cancelExport() else export() }

        val group = findViewById<ChipGroup>(R.id.ratios)
        ratios.forEachIndexed { i, (name, r) ->
            val chip = Chip(this).apply {
                text = name; isCheckable = true; isCheckedIconVisible = false; id = View.generateViewId()
                setOnClickListener { this@MainActivity.overlay.applyRatio(r) }
            }
            group.addView(chip)
            if (i == 0) chip.isChecked = true
        }
        overlay.onChange = { updateCropInfo() }

        range.setLabelFormatter { fmt((it * 1000).toLong()) }
        range.addOnChangeListener { slider, _, fromUser ->
            if (fromUser) {
                // Muestra el fotograma del extremo que se está moviendo
                val idx = slider.focusedThumbIndex.coerceAtLeast(0)
                player.pause()
                player.seekTo((slider.values[idx] * 1000).toLong())
            }
            updateTimes()
        }

        tick()

        // Video compartido desde otra app
        if (intent?.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { load(it) }
        }
    }

    private fun load(u: Uri) {
        cancelExport()
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(this, u)
            var w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
            var h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
            if (w == 0 || h == 0 || durationMs <= 0) throw IllegalStateException()
            uri = u
            overlay.setVideoSize(w, h)
        } catch (e: Exception) {
            status.text = "No se pudo leer este video."
            return
        } finally {
            mmr.release()
        }

        findViewById<View>(R.id.empty).visibility = View.GONE
        findViewById<View>(R.id.controls).visibility = View.VISIBLE
        val chips = findViewById<ChipGroup>(R.id.ratios)
        (chips.getChildAt(0) as Chip).isChecked = true
        overlay.applyRatio(null)

        val secs = durationMs / 1000f
        range.values = listOf(0f, 0f)   // evita valores fuera de rango al cambiar de video
        range.valueFrom = 0f
        range.valueTo = secs
        range.values = listOf(0f, secs)

        player.setMediaItem(MediaItem.fromUri(u))
        player.prepare()
        player.pause()
        progress.visibility = View.INVISIBLE
        status.text = ""
        updateTimes()
    }

    private val startMs get() = (range.values[0] * 1000).toLong()
    private val endMs get() = (range.values[1] * 1000).toLong()

    private fun togglePlay() {
        if (player.isPlaying) { player.pause(); return }
        val pos = player.currentPosition
        if (pos < startMs || pos >= endMs - 50) player.seekTo(startMs)
        player.play()
    }

    /** Reproduce solo la parte seleccionada. */
    private fun tick() {
        if (uri != null && player.isPlaying && player.currentPosition >= endMs) {
            player.pause(); player.seekTo(endMs)
        }
        if (uri != null) updateTimes()
        main.postDelayed({ tick() }, 50)
    }

    private fun updateTimes() {
        if (uri == null) return
        tTimes.text = "${fmt(player.currentPosition)}   ·   ${fmt(startMs)} → ${fmt(endMs)}   (${fmt(endMs - startMs)})"
    }

    private fun updateCropInfo() {
        if (uri == null || transformer != null) return
        val c = overlay.finalCrop()
        status.text = if (overlay.ratio == null) "Tamaño: ${overlay.videoW}×${overlay.videoH}"
        else "Tamaño: ${c[2]}×${c[3]}"
    }

    // ---------- Exportar ----------
    private fun export() {
        val u = uri ?: return
        player.pause()

        val trimmed = startMs > 0 || endMs < durationMs - 50
        val c = overlay.finalCrop()
        val W = overlay.videoW.toFloat(); val H = overlay.videoH.toFloat()
        val cropping = overlay.ratio != null &&
            (c[0] != 0 || c[1] != 0 || c[2] < overlay.videoW - 1 || c[3] < overlay.videoH - 1)

        val item = MediaItem.Builder().setUri(u).apply {
            if (trimmed) setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs)
                    .setEndPositionMs(endMs)
                    .build()
            )
        }.build()

        val videoEffects = mutableListOf<Effect>()
        if (cropping) {
            // Crop usa coordenadas normalizadas: x de -1 (izq) a 1 (der), y de -1 (abajo) a 1 (arriba)
            val left = c[0] / W * 2 - 1
            val right = (c[0] + c[2]) / W * 2 - 1
            val top = 1 - c[1] / H * 2
            val bottom = 1 - (c[1] + c[3]) / H * 2
            videoEffects += Crop(left, right, bottom, top)
        }
        val edited = EditedMediaItem.Builder(item)
            .setEffects(Effects(emptyList(), videoEffects))
            .build()

        val out = File(cacheDir, "export_${System.currentTimeMillis()}.mp4")
        tempFile = out
        val t0 = System.currentTimeMillis()

        val t = Transformer.Builder(this)
            // Si solo se corta la duración, se evita recodificar casi todo el video (mucho más rápido)
            .experimentalSetTrimOptimizationEnabled(trimmed && !cropping)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) {
                    transformer = null
                    status.text = "Guardando en la galería…"
                    saveToGallery(out, t0)
                }

                override fun onError(composition: Composition, result: ExportResult, e: ExportException) {
                    transformer = null
                    out.delete()
                    setBusy(false)
                    status.text = "Error: ${e.errorCodeName}"
                }
            })
            .build()
        transformer = t
        setBusy(true)
        status.text = "Procesando…"
        t.start(edited, out.absolutePath)
        pollProgress()
    }

    private fun pollProgress() {
        val t = transformer ?: return
        val holder = ProgressHolder()
        if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
            progress.isIndeterminate = false
            progress.setProgressCompat(holder.progress, true)
            status.text = "Procesando… ${holder.progress} %"
        }
        main.postDelayed({ pollProgress() }, 200)
    }

    private fun cancelExport() {
        transformer?.cancel()
        transformer = null
        tempFile?.delete()
        setBusy(false)
        status.text = if (uri != null) "Cancelado" else ""
    }

    private fun setBusy(busy: Boolean) {
        btnExport.text = if (busy) "Cancelar" else "Guardar video"
        progress.visibility = if (busy) View.VISIBLE else View.INVISIBLE
        progress.isIndeterminate = busy
        range.isEnabled = !busy
        overlay.isEnabled = !busy
        btnPlay.isEnabled = !busy
    }

    private fun saveToGallery(file: File, t0: Long) {
        io.execute {
            val name = "Recorte_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
            val ok = try {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Recortes")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val dest = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
                contentResolver.openOutputStream(dest)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                contentResolver.update(dest, values, null, null)
                true
            } catch (e: Exception) {
                false
            } finally {
                file.delete()
            }
            val secs = (System.currentTimeMillis() - t0) / 1000.0
            main.post {
                setBusy(false)
                status.text = if (ok) "Listo en %.1f s · Galería › Movies/Recortes/%s".format(secs, name)
                else "No se pudo guardar el video."
            }
        }
    }

    private fun fmt(ms: Long): String {
        val s = (ms.coerceAtLeast(0)) / 1000.0
        val m = (s / 60).toInt()
        return "%d:%04.1f".format(m, s - m * 60)
    }

    override fun onPause() {
        super.onPause()
        player.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        transformer?.cancel()
        player.release()
        io.shutdown()
    }
}
