package dev.tg9.media

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.AudioAttributes
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.airbnb.lottie.LottieAnimationView
import com.airbnb.lottie.LottieDrawable
import dev.tg9.Prefs
import dev.tg9.tg.Content
import dev.tg9.tg.Downloads
import dev.tg9.tg.Media
import dev.tg9.tg.Network
import dev.tg9.tg.Tg
import dev.tg9.tg.TgStore
import dev.tg9.tg.updates
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.util.zip.GZIPInputStream
import life.furrer.nine.core.ui.Dimens
import life.furrer.nine.core.ui.HintBar
import life.furrer.nine.core.ui.MenuItem
import life.furrer.nine.core.ui.MenuSheet
import life.furrer.nine.core.ui.NineActivity
import life.furrer.nine.core.ui.Palette
import life.furrer.nine.core.ui.dp
import life.furrer.nine.core.util.Async
import org.drinkless.tdlib.TdApi

private const val DOWNLOAD_PRIORITY = 32
private const val ZOOM = 2.5f
private const val SEEK_MS = 10_000
private const val TICK_MS = 500L

/** One photo or video full screen on black — photos, videos, round video messages, GIFs,
 *  stickers, and pictures or videos sent as files (see [Media]).
 *
 *  While the file downloads, Telegram's tiny inline preview stands in for it, with the progress
 *  under it. A photo zooms with OK and pans with the D-pad while zoomed. A video plays as soon as
 *  it's there: OK pauses, Left/Right seek ten seconds. Up/Down step to the previous/next photo or
 *  video in the chat (older is up, as in the chat itself). */
class MediaActivity : NineActivity() {

    private val main = Handler(Looper.getMainLooper())

    private lateinit var image: ImageView
    private lateinit var video: PlayerView
    private var player: ExoPlayer? = null
    private lateinit var lottie: LottieAnimationView
    private lateinit var status: TextView
    private lateinit var caption: TextView
    private lateinit var hintBar: HintBar
    private lateinit var menuSheet: MenuSheet

    private var chatId = 0L
    private var message: TdApi.Message? = null
    private var media: Media? = null

    /** What [image] shows, kept for the zoom matrix: the inline preview, then the real picture. */
    private var drawable: Drawable? = null
    private var localPath: String? = null

    /** A file this screen asked TDLib to download and hasn't yet seen finish; cancelled when the
     *  screen moves on, so walking past a big video doesn't keep downloading it, and when TG9
     *  leaves the screen ([onStop]), so nothing downloads while nobody's looking. */
    private var downloadingFileId = 0

    /** Set by [onStop] when it stopped a download, which [onStart] then picks up again. */
    private var resumeDownload = false
    private var awaitingDownloadOk = false
    private var videoReady = false
    private var navigating = false

    private var zoomed = false
    private var panX = 0f
    private var panY = 0f

    private val listener = Tg.Listener { update ->
        if (update is TdApi.UpdateFile && update.file.id == media?.file?.id) onFile(update.file)
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateHint()
            if (videoReady && player?.isPlaying == true) main.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        chatId = intent.getLongExtra(EXTRA_CHAT_ID, 0L)

        image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.MATRIX
            setBackgroundColor(Palette.BLACK)
        }
        video = PlayerView(this).apply {
            visibility = View.GONE
            useController = false
        }
        lottie = LottieAnimationView(this).apply {
            visibility = View.GONE
            repeatCount = LottieDrawable.INFINITE
            setFailureListener { error ->
                Log.w("TG9", "TGS sticker decode failed", error)
                visibility = View.GONE
                image.visibility = View.VISIBLE
                showStatus("Couldn't open this animated sticker")
            }
        }
        status = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Palette.GRAY_DIM)
            setShadowLayer(4f, 0f, 0f, Palette.BLACK)
            text = "Loading…"
        }
        caption = TextView(this).apply {
            textSize = 13f
            maxLines = 3
            setTextColor(Palette.GRAY_DIM)
            setPadding(dp(Dimens.SIDE_PADDING_DP), dp(4), dp(Dimens.SIDE_PADDING_DP), dp(4))
            visibility = View.GONE
        }
        hintBar = HintBar(this)
        menuSheet = MenuSheet(this)
        val stage = FrameLayout(this).apply {
            setBackgroundColor(Palette.BLACK)
            addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(video, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
            addView(lottie, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
            addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(caption)
            addView(hintBar)
        }
        setContentView(
            FrameLayout(this).apply {
                addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(menuSheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            },
        )
        image.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyMatrix() }
        Tg.addListener(updates(TdApi.UpdateFile::class), listener)
        updateHint()

        val messageId = intent.getLongExtra(EXTRA_MESSAGE_ID, 0L)
        Tg.request<TdApi.Message>(TdApi.GetMessage(chatId, messageId), onError = { showStatus(it.message) }) { show(it) }
    }

    override fun onPause() {
        super.onPause()
        if (videoReady) player?.pause()
        main.removeCallbacks(ticker)
        updateHint()
    }

    override fun onStart() {
        super.onStart()
        if (!resumeDownload) return
        resumeDownload = false
        media?.let { startDownload(TgStore.latest(it.file)) }
    }

    override fun onStop() {
        super.onStop()
        if (downloadingFileId == 0 || isFinishing) return
        cancelDownload()
        resumeDownload = true
    }

    override fun onDestroy() {
        super.onDestroy()
        Tg.removeListener(listener)
        main.removeCallbacks(ticker)
        cancelDownload()
        player?.release()
        player = null
        lottie.cancelAnimation()
        (drawable as? AnimatedImageDrawable)?.stop()
        image.setImageDrawable(null)
        drawable = null
    }

    // ── Showing a message ───────────────────────────────────────────────────────────────────

    private fun show(next: TdApi.Message) {
        reset()
        message = next
        val found = Media.of(next.content)
        media = found
        val text = Content.text(next.content).trim()
        caption.text = text
        caption.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        if (found == null) {
            showStatus("Nothing to show for this message")
            updateHint()
            return
        }
        // Marks a round video message watched, as opening it in Telegram does.
        Tg.send(TdApi.OpenMessageContent(chatId, next.id))
        showMinithumbnail(found.minithumbnail)
        val file = TgStore.latest(found.file)
        when {
            file.local.isDownloadingCompleted -> open(file.local.path)
            Downloads.waitsForOk(fileBytes(file), Network.current, Prefs.mobileMediaWhenOpened(this)) &&
                !file.local.isDownloadingActive -> {
                awaitingDownloadOk = true
                val where = if (Network.current.isMobile) " · mobile data" else ""
                showStatus("${kindName(found)} · ${Content.fileSize(fileBytes(file))}$where\nok to download")
            }
            else -> startDownload(file)
        }
        updateHint()
    }

    /** Back to an empty stage before the next message, so nothing of the previous one (its
     *  picture, its playing video, its download) carries over. */
    private fun reset() {
        cancelDownload()
        resumeDownload = false
        main.removeCallbacks(ticker)
        player?.release()
        player = null
        video.player = null
        video.visibility = View.GONE
        lottie.cancelAnimation()
        lottie.visibility = View.GONE
        videoReady = false
        (drawable as? AnimatedImageDrawable)?.stop()
        drawable = null
        image.setImageDrawable(null)
        image.visibility = View.VISIBLE
        localPath = null
        awaitingDownloadOk = false
        zoomed = false
        panX = 0f
        panY = 0f
    }

    /** Telegram's ~40 px JPEG preview, stretched: blurry, but instantly there. */
    private fun showMinithumbnail(mini: TdApi.Minithumbnail?) {
        val data = mini?.data ?: return
        val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return
        setDrawable(BitmapDrawable(resources, bitmap))
    }

    private fun setDrawable(d: Drawable) {
        (drawable as? AnimatedImageDrawable)?.stop()
        drawable = d
        image.setImageDrawable(d)
        applyMatrix()
        (d as? AnimatedImageDrawable)?.start()
    }

    // ── Downloading ─────────────────────────────────────────────────────────────────────────

    private fun startDownload(file: TdApi.File) {
        awaitingDownloadOk = false
        downloadingFileId = file.id
        showStatus("Downloading…")
        Tg.send(TdApi.DownloadFile(file.id, DOWNLOAD_PRIORITY, 0, 0, false)) { result ->
            when (result) {
                is TdApi.File -> if (result.id == media?.file?.id) onFile(result)
                is TdApi.Error -> if (file.id == media?.file?.id) {
                    downloadingFileId = 0
                    awaitingDownloadOk = true
                    showStatus("Couldn't download: ${result.message}")
                    updateHint()
                }
                else -> {}
            }
        }
        updateHint()
    }

    private fun onFile(file: TdApi.File) {
        if (localPath != null) return
        if (file.local.isDownloadingCompleted) {
            downloadingFileId = 0
            open(file.local.path)
            return
        }
        if (downloadingFileId != file.id) return
        if (!file.local.isDownloadingActive) {
            downloadingFileId = 0
            awaitingDownloadOk = true
            showStatus("Download stopped · ok to retry")
            updateHint()
            return
        }
        val total = fileBytes(file)
        val done = file.local.downloadedPrefixSize
        showStatus(if (total > 0) "Downloading ${(done * 100 / total).coerceIn(0, 99)}% of ${Content.fileSize(total)}" else "Downloading…")
    }

    private fun cancelDownload() {
        val id = downloadingFileId
        if (id != 0) Tg.send(TdApi.CancelDownloadFile(id, false))
        downloadingFileId = 0
    }

    private fun fileBytes(file: TdApi.File): Long = if (file.size > 0) file.size else file.expectedSize

    // ── Opening the downloaded file ─────────────────────────────────────────────────────────

    private fun open(path: String) {
        localPath = path
        when (val current = media) {
            is Media.Image -> decodeImage(path)
            is Media.Video -> playVideo(path, current)
            is Media.Lottie -> playLottie(path)
            null -> {}
        }
        updateHint()
    }

    /** Decoded off the main thread by the platform decoder (which also plays GIF and animated
     *  WebP), sampled down to about twice the screen so a zoomed photo keeps detail without
     *  holding a full-resolution bitmap in a small phone's memory. */
    private fun decodeImage(path: String) {
        val forMessage = message?.id
        val target = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) * 2
        showStatus(null)
        Async.run(
            background = {
                runCatching {
                    ImageDecoder.decodeDrawable(ImageDecoder.createSource(File(path))) { decoder, info, _ ->
                        decoder.setTargetSampleSize(decodeSampleSize(info.size.width, info.size.height, target))
                    }
                }.onFailure { Log.w("TG9", "decode image", it) }.getOrNull()
            },
            onResult = { decoded ->
                if (isDestroyed || message?.id != forMessage) return@run
                if (decoded == null) {
                    showStatus("Couldn't open this picture")
                } else {
                    setDrawable(decoded)
                }
            },
        )
    }

    private fun playVideo(path: String, current: Media.Video) {
        showStatus(null)
        if (!current.muted) VoicePlayer.stop()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val exo = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, !current.muted)
            .build()
            .apply {
                repeatMode = if (current.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                volume = if (current.muted) 0f else 1f
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            videoReady = true
                            image.visibility = View.GONE
                            status.visibility = View.GONE
                            startTicker()
                        } else if (playbackState == Player.STATE_ENDED) updateHint()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.w("TG9", "video playback failed: ${error.errorCodeName}", error)
                        showStatus("Can't play this video (${error.errorCodeName})")
                        video.visibility = View.GONE
                        image.visibility = View.VISIBLE
                        videoReady = false
                        updateHint()
                    }
                })
            }
        player = exo
        video.player = exo
        video.visibility = View.VISIBLE
        exo.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(File(path))))
        exo.prepare()
        exo.playWhenReady = true
    }

    /** Telegram TGS files are gzip-compressed Lottie JSON. Inflate away from the UI thread. */
    private fun playLottie(path: String) {
        showStatus("Loading sticker…")
        val forMessage = message?.id
        Async.run(
            background = {
                runCatching {
                    GZIPInputStream(FileInputStream(path)).use { input ->
                        ByteArrayOutputStream().use { output ->
                            val buffer = ByteArray(8 * 1024)
                            var total = 0
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= 10 * 1024 * 1024) { "TGS is too large after decompression" }
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                    }
                }.getOrNull()
            },
            onResult = { json ->
                if (isDestroyed || message?.id != forMessage) return@run
                if (json == null) {
                    showStatus("Couldn't open this animated sticker")
                } else {
                    runCatching {
                        lottie.setAnimation(ByteArrayInputStream(json), "tgs-${forMessage ?: 0}")
                        lottie.visibility = View.VISIBLE
                        image.visibility = View.GONE
                        showStatus(null)
                        lottie.playAnimation()
                    }.onFailure {
                        Log.w("TG9", "TGS sticker decode failed", it)
                        showStatus("Couldn't open this animated sticker")
                    }
                }
            },
        )
    }

    private fun showStatus(text: String?) {
        status.text = text.orEmpty()
        status.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun kindName(media: Media): String = when (val content = message?.content) {
        is TdApi.MessageVideoNote -> "Video message"
        is TdApi.MessageAnimation -> "GIF"
        is TdApi.MessageSticker -> "Sticker"
        is TdApi.MessageDocument -> content.document.fileName.ifBlank { "File" }
        else -> if (media is Media.Video) "Video" else "Photo"
    }

    // ── Zoom ────────────────────────────────────────────────────────────────────────────────

    private fun applyMatrix() {
        val d = drawable ?: return
        val placed = place(
            d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat(),
            image.width.toFloat(), image.height.toFloat(),
            zoomed, ZOOM, panX, panY,
        ) ?: return
        panX = placed.panX
        panY = placed.panY
        image.imageMatrix = Matrix().apply {
            postScale(placed.scale, placed.scale)
            postTranslate(placed.left, placed.top)
        }
    }

    private fun canZoom(): Boolean = media is Media.Image && localPath != null && drawable != null

    private fun toggleZoom() {
        if (!canZoom()) return
        zoomed = !zoomed
        panX = 0f
        panY = 0f
        applyMatrix()
        updateHint()
    }

    private fun pan(dx: Float, dy: Float) {
        panX += dx
        panY += dy
        applyMatrix()
    }

    // ── Video controls ──────────────────────────────────────────────────────────────────────

    private fun togglePlay() {
        if (!videoReady) return
        val exo = player ?: return
        if (exo.isPlaying) exo.pause() else exo.play()
        startTicker()
    }

    private fun seek(deltaMs: Int) {
        if (!videoReady) return
        val exo = player ?: return
        val duration = exo.duration.coerceAtLeast(0)
        exo.seekTo((exo.currentPosition + deltaMs).coerceIn(0, duration))
        updateHint()
    }

    private fun startTicker() {
        main.removeCallbacks(ticker)
        main.post(ticker)
    }

    // ── Previous / next ─────────────────────────────────────────────────────────────────────

    /** Finds the nearest older ([direction] -1) or newer (+1) message of the same kind. Asks for
     *  a window around the current message and picks the neighbour by id, which doesn't depend on
     *  whether TDLib counts the starting message in or out. */
    private fun step(direction: Int) {
        val current = message ?: return
        val filter = Media.neighbourFilter(current.content) ?: return
        if (navigating) return
        navigating = true
        Tg.request<TdApi.FoundChatMessages>(
            TdApi.SearchChatMessages(chatId, null, "", null, current.id, -5, 10, filter),
            onError = { navigating = false },
        ) { found ->
            navigating = false
            if (isDestroyed || message?.id != current.id) return@request
            val next = neighbour(found.messages, current.id, direction)
            if (next == null) {
                hintBar.setText(if (direction < 0) "this is the oldest one" else "this is the newest one")
            } else {
                show(next)
            }
        }
    }

    // ── Hint and keys ───────────────────────────────────────────────────────────────────────

    private fun updateHint() {
        val canStep = Media.neighbourFilter(message?.content) != null
        val stepHint = if (canStep) " · ↑↓ prev/next" else ""
        hintBar.setText(
            when {
                awaitingDownloadOk -> "ok download$stepHint · ‹ back"
                localPath == null -> "* menu$stepHint · ‹ back"
                media is Media.Video && videoReady -> {
                    val exo = player
                    val position = if (exo == null) "Loading video…" else "${Content.duration((exo.currentPosition / 1000).toInt())} / ${Content.duration((exo.duration.coerceAtLeast(0) / 1000).toInt())}"
                    "$position · ok ${if (exo?.isPlaying == true) "pause" else "play"} · ←→ 10 s$stepHint"
                }
                zoomed -> "✥ pan · ok zoom out · ‹ back"
                canZoom() -> "ok zoom$stepHint · * menu · ‹ back"
                else -> "* menu$stepHint · ‹ back"
            },
        )
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (menuSheet.handleKeyDown(keyCode, event)) return true
        val panStep = image.width / 4f
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> when {
                awaitingDownloadOk -> media?.let { startDownload(TgStore.latest(it.file)) }
                media is Media.Video -> togglePlay()
                else -> toggleZoom()
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> when {
                zoomed -> pan(panStep, 0f)
                videoReady -> seek(-SEEK_MS)
                else -> step(-1)
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> when {
                zoomed -> pan(-panStep, 0f)
                videoReady -> seek(SEEK_MS)
                else -> step(1)
            }
            KeyEvent.KEYCODE_DPAD_UP -> if (zoomed) pan(0f, panStep) else step(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (zoomed) pan(0f, -panStep) else step(1)
            KeyEvent.KEYCODE_STAR -> openMenu()
            KeyEvent.KEYCODE_BACK -> finish()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    private fun openMenu() {
        val current = media
        val items = mutableListOf<MenuItem>()
        if (awaitingDownloadOk && current != null) items += MenuItem("Download") { startDownload(TgStore.latest(current.file)) }
        if (videoReady) items += MenuItem(if (player?.isPlaying == true) "Pause" else "Play") { togglePlay() }
        if (canZoom()) items += MenuItem(if (zoomed) "Zoom out" else "Zoom in") { toggleZoom() }
        if (localPath != null && current != null) items += MenuItem("Save to phone") { save(current) }
        if (Media.neighbourFilter(message?.content) != null) {
            items += MenuItem("Previous") { step(-1) }
            items += MenuItem("Next") { step(1) }
        }
        items += MenuItem("Back to chat") { finish() }
        menuSheet.show(items)
    }

    private fun save(current: Media) {
        val path = localPath ?: return
        val name = (message?.content as? TdApi.MessageDocument)?.document?.fileName?.takeIf { it.isNotBlank() } ?: File(path).name
        hintBar.setText("saving…")
        Async.run(
            background = { SaveToPhone.save(applicationContext, path, name, current.mimeType) },
            onResult = { where -> if (!isDestroyed) hintBar.setText(if (where != null) "saved to $where" else "couldn't save") },
        )
    }

    companion object {
        private const val EXTRA_CHAT_ID = "chat_id"
        private const val EXTRA_MESSAGE_ID = "message_id"

        fun intentFor(context: Context, chatId: Long, messageId: Long): Intent =
            Intent(context, MediaActivity::class.java)
                .putExtra(EXTRA_CHAT_ID, chatId)
                .putExtra(EXTRA_MESSAGE_ID, messageId)
    }
}
