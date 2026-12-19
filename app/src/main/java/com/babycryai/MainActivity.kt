package com.babycryai

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt

class MainActivity : Activity() {
    private val sampleRate = 16000
    private val permissionRequest = 41
    private lateinit var status: TextView
    private lateinit var result: TextView
    private lateinit var recordButton: Button
    private var recording = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 28)
            setBackgroundColor(0xFFFFF8F3.toInt())
        }
        scroll.addView(root)
        fun addText(value: String, size: Float, color: Int = 0xFF263238.toInt(), bold: Boolean = false): TextView {
            val view = TextView(this).apply {
                text = value
                textSize = size
                setTextColor(color)
                if (bold) setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(0, 8, 0, 8)
            }
            root.addView(view)
            return view
        }
        addText("BabyCry AI", 30f, 0xFF7A4565.toInt(), true)
        addText("Акустический помощник для родителей", 16f)
        addText("Запишите несколько секунд плача. Приложение оценит характеристики звука прямо на телефоне. Это экспериментальный анализатор, а не медицинская диагностика и не способ достоверно определить потребность ребёнка.", 14f)
        recordButton = Button(this).apply {
            text = "Записать 6 секунд"
            isAllCaps = false
            setOnClickListener { beginRecording() }
        }
        root.addView(recordButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 18 })
        status = addText("Готов к записи", 15f, 0xFF455A64.toInt(), true)
        addText("Результат анализа", 20f, 0xFF7A4565.toInt(), true)
        result = addText("Пока нет записи. Для более полезного результата запишите плач без музыки и громких посторонних звуков.", 15f)
        addText("Важно: если ребёнку трудно дышать, он синеет или резко бледнеет, необычно вялый, не реагирует, у него судороги, высокая температура или непрерывный необычный крик — не ждите анализа приложения, обратитесь за медицинской помощью.", 13f, 0xFF9C2F2F.toInt(), true)
        addText("Конфиденциальность: аудио обрабатывается в памяти устройства и не отправляется на сервер.", 13f)
        setContentView(scroll)
    }

    private fun beginRecording() {
        if (recording) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), permissionRequest)
            return
        }
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) {
            status.text = "Микрофон недоступен на этом устройстве."
            return
        }
        recording = true
        recordButton.isEnabled = false
        status.text = "Слушаю… держите телефон на безопасном расстоянии от ребёнка."
        thread {
            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, sampleRate * 2))
                if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Не удалось запустить микрофон")
                val samples = ShortArray(sampleRate * 6)
                recorder.startRecording()
                var offset = 0
                while (offset < samples.size) {
                    val count = recorder.read(samples, offset, samples.size - offset)
                    if (count <= 0) throw IllegalStateException("Ошибка чтения аудио")
                    offset += count
                }
                recorder.stop()
                val analysis = analyze(samples)
                runOnUiThread {
                    status.text = "Запись завершена"
                    result.text = analysis
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Не удалось записать звук: ${e.message ?: "ошибка микрофона"}" }
            } finally {
                try { recorder?.release() } catch (_: Exception) {}
                runOnUiThread {
                    recording = false
                    recordButton.isEnabled = true
                }
            }
        }
    }

    private fun analyze(audio: ShortArray): String {
        val x = DoubleArray(audio.size) { audio[it].toDouble() / 32768.0 }
        val rms = sqrt(x.sumOf { it * it } / x.size)
        var crossings = 0
        for (i in 1 until x.size) if ((x[i] >= 0) != (x[i - 1] >= 0)) crossings++
        val zcr = crossings.toDouble() / (x.size - 1)
        val peak = x.maxOf { abs(it) }
        val frameRms = (0 until x.size / 1600).map { frame ->
            val start = frame * 1600
            sqrt((start until start + 1600).sumOf { x[it] * x[it] } / 1600.0)
        }
        val active = frameRms.count { it > 0.015 }
        val variability = if (frameRms.isNotEmpty()) {
            val mean = frameRms.average()
            sqrt(frameRms.sumOf { (it - mean) * (it - mean) } / frameRms.size)
        } else 0.0
        val soundLevel = when {
            rms < 0.006 -> "очень тихий сигнал"
            rms < 0.035 -> "тихий сигнал"
            rms < 0.12 -> "средняя интенсивность"
            else -> "высокая интенсивность"
        }
        val likelyVocalization = rms >= 0.006 && active >= 2 && zcr in 0.005..0.45
        val activePercent = String.format(Locale.getDefault(), "%.0f", active * 100.0 / frameRms.size)
        val sb = StringBuilder()
        sb.append(if (likelyVocalization) "Обнаружен звук, похожий на продолжительную вокализацию/плач. Это не определение причины.\n\n" else "Устойчивый плач по этой короткой записи уверенно не выделен. Возможно, ребёнок не плакал всё время или микрофон был далеко.\n\n")
        sb.append("Акустические показатели:\n")
        sb.append("• Уровень сигнала: $soundLevel\n")
        sb.append("• Средняя энергия (RMS): ${String.format(Locale.getDefault(), "%.1f", rms * 100)}%\n")
        sb.append("• Активные фрагменты: $activePercent% записи\n")
        sb.append("• Переходы через ноль: ${String.format(Locale.getDefault(), "%.3f", zcr)}\n")
        sb.append("• Пиковый уровень: ${String.format(Locale.getDefault(), "%.1f", peak * 100)}%\n")
        sb.append("• Изменчивость громкости: ${String.format(Locale.getDefault(), "%.3f", variability)}\n\n")
        sb.append("Пока нельзя научно обоснованно выбрать между голодом, усталостью, газами, дискомфортом или болью только по этим значениям. Проверьте базовые потребности ребёнка и его состояние.")
        return sb.toString()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequest && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) beginRecording()
        else Toast.makeText(this, "Для анализа необходимо разрешение на микрофон.", Toast.LENGTH_LONG).show()
    }
}
