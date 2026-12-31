package lantern.app

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import lantern.core.wav

private const val RATE = 16000 // what Whisper listens at

/** The longest recording: two minutes. */
private const val MOST = RATE * 2 * 120

/** Records from the microphone into memory. Nothing is written to storage. */
class Recorder private constructor(private val record: AudioRecord, onFull: () -> Unit) {
    private val heard = ByteArrayOutputStream()

    @Volatile
    private var going = true

    private val reading = thread {
        val buffer = ByteArray(3200) // a tenth of a second
        while (going && heard.size() < MOST) {
            val read = record.read(buffer, 0, buffer.size)
            if (read <= 0) break
            heard.write(buffer, 0, read)
        }
        if (going) onFull()
    }

    /** Ends the recording and gives it as a WAV. */
    fun finish(): ByteArray {
        end()
        return wav(heard.toByteArray(), RATE)
    }

    /** Ends the recording and drops it. */
    fun end() {
        if (!going) return
        going = false
        reading.join()
        record.stop()
        record.release()
    }

    companion object {
        /** The permission must have been granted. [onFull] is called from another thread. */
        @SuppressLint("MissingPermission")
        fun start(onFull: () -> Unit): Recorder? {
            val least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (least <= 0) return null
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(least, RATE),
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return null
            }
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                record.release()
                return null
            }
            return Recorder(record, onFull)
        }
    }
}

private class Bytes(private val data: ByteArray) : MediaDataSource() {
    override fun getSize() = data.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= data.size) return -1
        val count = minOf(size, data.size - position.toInt())
        data.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }

    override fun close() {}
}

/** Plays a WAV to its end; cancelling stops it. */
suspend fun play(sound: ByteArray) = suspendCancellableCoroutine { waiting ->
    val player = MediaPlayer()
    waiting.invokeOnCancellation { player.release() }
    try {
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        player.setDataSource(Bytes(sound))
        player.setOnCompletionListener {
            it.release()
            waiting.resume(Unit)
        }
        player.setOnErrorListener { it, what, _ ->
            it.release()
            waiting.resumeWithException(IOException("can't play the sound ($what)"))
            true
        }
        player.prepare()
        player.start()
    } catch (e: IOException) {
        player.release()
        waiting.resumeWithException(e)
    }
}
