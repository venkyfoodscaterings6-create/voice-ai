package com.example.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * 100% SILENT AudioRecord Voice Activity Detection (VAD) loop (16kHz, MONO, PCM_16BIT).
 * - Sensitive threshold: RMS > 400 starts speech capture immediately.
 * - 1.2s of trailing silence ends speech capture and emits a valid 16kHz mono WAV byte array.
 * - Reports live RMS levels in real time for the Setup screen's Mic Level Bar.
 */
class SilentAudioVadRecorder(
    private val scope: CoroutineScope
) {
    private var vadJob: Job? = null

    @Volatile
    private var activeRecord: AudioRecord? = null

    fun isRunning(): Boolean = vadJob?.isActive == true

    @SuppressLint("MissingPermission")
    fun startMonitoring(
        captureFullUtteranceWav: Boolean,
        onAudioLevel: (rms: Int, normalized: Float, speechActive: Boolean) -> Unit,
        onSpeechStarted: () -> Unit,
        onUtteranceWavCaptured: (ByteArray) -> Unit,
        onSpeechDetectedHandoff: () -> Unit,
        onRecorderError: (String) -> Unit
    ) {
        stopAndRelease()

        vadJob = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                onRecorderError("AudioRecord unsupported on this device")
                return@launch
            }

            val bufferSizeBytes = maxOf(minBuf * 2, FRAME_SAMPLES * 2 * 4)
            val recorder = createAudioRecord(bufferSizeBytes)
            if (recorder == null) {
                onRecorderError("Microphone could not initialize")
                return@launch
            }

            activeRecord = recorder
            try {
                recorder.startRecording()
            } catch (e: Exception) {
                releaseRecorder(recorder)
                onRecorderError("Microphone busy: ${e.message}")
                return@launch
            }

            val frame = ShortArray(FRAME_SAMPLES)
            val preRollFrames = ArrayDeque<ShortArray>(PRE_ROLL_FRAME_COUNT + 1)
            val utteranceBuffer = ByteArrayOutputStream()

            var consecutiveSpeechFrames = 0
            var silentFramesSinceSpeech = 0
            var capturingSpeech = false
            var capturedFrameCount = 0
            var levelEmitCounter = 0

            try {
                while (isActive) {
                    val readCount = recorder.read(frame, 0, frame.size)
                    if (readCount <= 0) continue

                    val rms = computeRms(frame, readCount)
                    levelEmitCounter++
                    if (levelEmitCounter >= 2) {
                        levelEmitCounter = 0
                        val normalized = (rms / 3500.0).toFloat().coerceIn(0f, 1f)
                        onAudioLevel(rms.toInt(), normalized, capturingSpeech)
                    }

                    val isSpeechFrame = rms > SPEECH_START_RMS

                    if (!capturingSpeech) {
                        val copy = frame.copyOf(readCount)
                        if (preRollFrames.size >= PRE_ROLL_FRAME_COUNT) {
                            preRollFrames.removeFirst()
                        }
                        preRollFrames.addLast(copy)

                        if (isSpeechFrame) {
                            consecutiveSpeechFrames++
                            if (consecutiveSpeechFrames >= SPEECH_START_FRAMES) {
                                capturingSpeech = true
                                silentFramesSinceSpeech = 0
                                capturedFrameCount = 0
                                onAudioLevel(rms.toInt(), (rms / 3500.0).toFloat().coerceIn(0f, 1f), true)
                                onSpeechStarted()

                                if (!captureFullUtteranceWav) {
                                    releaseRecorder(recorder)
                                    onSpeechDetectedHandoff()
                                    return@launch
                                }

                                utteranceBuffer.reset()
                                preRollFrames.forEach { buffered ->
                                    appendShortsLittleEndian(utteranceBuffer, buffered, buffered.size)
                                    capturedFrameCount++
                                }
                                preRollFrames.clear()
                            }
                        } else {
                            consecutiveSpeechFrames = 0
                        }
                    } else {
                        appendShortsLittleEndian(utteranceBuffer, frame, readCount)
                        capturedFrameCount++

                        if (rms > SPEECH_CONTINUE_RMS) {
                            silentFramesSinceSpeech = 0
                        } else {
                            silentFramesSinceSpeech++
                        }

                        val silenceComplete = silentFramesSinceSpeech >= TRAILING_SILENCE_FRAMES
                        val maxLengthReached = capturedFrameCount >= MAX_UTTERANCE_FRAMES

                        if (silenceComplete || maxLengthReached) {
                            capturingSpeech = false
                            consecutiveSpeechFrames = 0
                            silentFramesSinceSpeech = 0
                            onAudioLevel(rms.toInt(), (rms / 3500.0).toFloat().coerceIn(0f, 1f), false)

                            if (capturedFrameCount >= MIN_UTTERANCE_FRAMES) {
                                val wavBytes = encodePcmToWav(
                                    pcmBytes = utteranceBuffer.toByteArray(),
                                    sampleRate = SAMPLE_RATE_HZ,
                                    channels = 1,
                                    bitsPerSample = 16
                                )
                                utteranceBuffer.reset()
                                onUtteranceWavCaptured(wavBytes)
                            } else {
                                utteranceBuffer.reset()
                            }
                        }
                    }
                }
            } finally {
                onAudioLevel(0, 0f, false)
                releaseRecorder(recorder)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferSizeBytes: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        )
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSizeBytes
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    fun stopAndRelease() {
        vadJob?.cancel()
        vadJob = null
        val rec = activeRecord
        activeRecord = null
        if (rec != null) {
            releaseRecorder(rec)
        }
    }

    private fun releaseRecorder(recorder: AudioRecord) {
        if (activeRecord === recorder) {
            activeRecord = null
        }
        runCatching {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                recorder.stop()
            }
        }
        runCatching { recorder.release() }
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_SAMPLES = 512 // 32ms per frame
        const val SPEECH_START_RMS = 400.0 // Sensitive RMS threshold to detect voice immediately
        const val SPEECH_CONTINUE_RMS = 320.0
        const val TRAILING_SILENCE_FRAMES = 38 // 38 * 32ms = 1.216s of silence ends speech
        private const val PRE_ROLL_FRAME_COUNT = 12 // ~384ms pre-roll so first words aren't clipped
        private const val SPEECH_START_FRAMES = 2 // ~64ms fast speech onset trigger
        private const val MIN_UTTERANCE_FRAMES = 10 // ~320ms minimum utterance
        private const val MAX_UTTERANCE_FRAMES = 340 // ~10.8s max utterance

        fun computeRms(samples: ShortArray, count: Int = samples.size): Double {
            if (count <= 0) return 0.0
            var sumSq = 0.0
            for (i in 0 until count) {
                val s = samples[i].toDouble()
                sumSq += s * s
            }
            return sqrt(sumSq / count)
        }

        private fun appendShortsLittleEndian(out: ByteArrayOutputStream, data: ShortArray, count: Int) {
            for (i in 0 until count) {
                val v = data[i].toInt()
                out.write(v and 0xFF)
                out.write((v shr 8) and 0xFF)
            }
        }

        fun encodePcmToWav(
            pcmBytes: ByteArray,
            sampleRate: Int = SAMPLE_RATE_HZ,
            channels: Int = 1,
            bitsPerSample: Int = 16
        ): ByteArray {
            val byteRate = sampleRate * channels * bitsPerSample / 8
            val blockAlign = channels * bitsPerSample / 8
            val dataSize = pcmBytes.size
            val chunkSize = 36 + dataSize

            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(chunkSize)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1) // PCM
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort(blockAlign.toShort())
                putShort(bitsPerSample.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataSize)
            }

            val wav = ByteArray(44 + dataSize)
            System.arraycopy(header.array(), 0, wav, 0, 44)
            System.arraycopy(pcmBytes, 0, wav, 44, dataSize)
            return wav
        }
    }
}
