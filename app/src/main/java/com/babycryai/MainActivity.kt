package com.babycryai

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.tensorflow.lite.Interpreter
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class MainActivity : Activity() {
    private val sampleRate = 16000
    private val recordingSeconds = 8
    private val permissionRequest = 41
    private lateinit var status: TextView
    private lateinit var result: TextView
    private lateinit var recordButton: Button
    private lateinit var waveform: WaveformView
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
        addText("Акустический помощник для родителей · версия 0.3", 15f)
        addText("Запишите 8 секунд звука. Нейросеть YAMNet сравнивает запись с 521 классом звуков: плач младенца, речь, шумы и другие события. Анализ выполняется на телефоне. Это не медицинская диагностика и не определение причины плача.", 14f)
        waveform = WaveformView(this)
        root.addView(waveform, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 110).apply { topMargin = 8; bottomMargin = 8 })
        recordButton = Button(this).apply {
            text = "Записать 8 секунд"
            isAllCaps = false
            setOnClickListener { beginRecording() }
        }
        root.addView(recordButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = 12 })
        status = addText("Готов к записи", 15f, 0xFF455A64.toInt(), true)
        addText("Результат анализа", 20f, 0xFF7A4565.toInt(), true)
        result = addText("Пока нет записи. Постарайтесь записать звук без музыки, телевизора и разговоров рядом с микрофоном.", 15f)
        addText("Важно: если ребёнку трудно дышать, он синеет или резко бледнеет, необычно вялый, не реагирует, у него судороги, высокая температура или непрерывный необычный крик — не ждите анализа приложения, обратитесь за медицинской помощью.", 13f, 0xFF9C2F2F.toInt(), true)
        addText("Конфиденциальность: аудио анализируется в памяти устройства, не сохраняется и не отправляется на сервер.", 13f)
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
        waveform.setLevels(emptyList())
        thread {
            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, sampleRate * 2))
                if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Не удалось запустить микрофон")
                val samples = ShortArray(sampleRate * recordingSeconds)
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
                    status.text = "Запись завершена · $recordingSeconds секунд"
                    waveform.setLevels(analysis.waveform)
                    result.text = analysis.report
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

    private data class Frame(val rms: Double, val zcr: Double, val pitch: Double, val periodicity: Double)
    private data class Analysis(val report: String, val waveform: List<Float>)

    private fun analyze(audio: ShortArray): Analysis {
        val frameSize = 400 // 25 ms
        val hop = 160 // 10 ms
        val frames = ArrayList<Frame>()
        val waveform = ArrayList<Float>()
        var cursor = 0
        while (cursor + frameSize <= audio.size) {
            var energy = 0.0
            var crossings = 0
            var peak = 0.0
            for (i in 0 until frameSize) {
                val value = audio[cursor + i].toDouble() / 32768.0
                energy += value * value
                peak = max(peak, abs(value))
                if (i > 0) {
                    val previous = audio[cursor + i - 1].toInt()
                    if ((audio[cursor + i].toInt() >= 0) != (previous >= 0)) crossings++
                }
            }
            val rms = sqrt(energy / frameSize)
            val zcr = crossings.toDouble() / frameSize
            val (pitch, periodicity) = estimatePitch(audio, cursor, frameSize)
            frames.add(Frame(rms, zcr, pitch, periodicity))
            waveform.add((peak * 3.5).coerceIn(0.02, 1.0).toFloat())
            cursor += hop
        }
        if (frames.isEmpty()) return Analysis("Недостаточно аудиоданных для анализа.", emptyList())

        val sortedEnergy = frames.map { it.rms }.sorted()
        val noiseFloor = sortedEnergy[(sortedEnergy.size * 0.20).toInt().coerceIn(0, sortedEnergy.lastIndex)]
        val threshold = max(0.008, noiseFloor * 2.7)
        val active = frames.map { it.rms > threshold && it.zcr < 0.48 }
        val activeCount = active.count { it }
        val activePercent = activeCount * 100.0 / frames.size

        // Merge brief gaps; count only sustained sound events.
        val segments = ArrayList<Pair<Int, Int>>()
        var start = -1
        var lastActive = -1
        for (i in active.indices) {
            if (active[i]) {
                if (start < 0) start = i
                lastActive = i
            } else if (start >= 0 && i - lastActive > 20) {
                if (lastActive - start >= 12) segments.add(start to lastActive)
                start = -1
                lastActive = -1
            }
        }
        if (start >= 0 && lastActive - start >= 12) segments.add(start to lastActive)
        val durations = segments.map { (start, end) -> (end - start) * 10 + 10 }
        val longest = durations.maxOrNull() ?: 0
        val pauses = max(0, segments.size - 1)
        val voicedPitches = frames.filter { it.pitch > 0.0 && it.periodicity > 0.35 && it.rms > threshold }.map { it.pitch }.sorted()
        val medianPitch = if (voicedPitches.isNotEmpty()) voicedPitches[voicedPitches.size / 2] else 0.0
        val pitchRange = if (voicedPitches.size >= 4) voicedPitches.last() - voicedPitches.first() else 0.0
        val meanRms = sqrt(frames.sumOf { it.rms * it.rms } / frames.size)
        val peakRms = frames.maxOf { it.rms }
        val soundDetected = activePercent >= 8.0
        val sustained = longest >= 300
        val acousticSummary = when {
            !soundDetected -> "Заметный устойчивый звук не выделен. Возможно, запись тихая или микрофон далеко."
            sustained && pauses <= 2 -> "Есть продолжительный громкий/голосоподобный фрагмент. Это может соответствовать плачу, но не подтверждает его."
            sustained -> "Обнаружены продолжительные звуковые фрагменты с паузами. По одним признакам нельзя подтвердить, что это плач."
            else -> "Звук присутствует, но устойчивый продолжительный фрагмент не выделен."
        }
        val locale = Locale("ru", "RU")
        val soundClassification = classifySound(audio)
        val report = buildString {
            append(soundClassification).append("\n\n")
            append(acousticSummary).append("\n\n")
            append("Динамика записи\n")
            append("• Активный звук: ${String.format(locale, "%.0f", activePercent)}% времени\n")
            append("• Выделено устойчивых фрагментов: ${segments.size}\n")
            append("• Самый длинный фрагмент: ${longest / 1000} сек ${longest % 1000} мс\n")
            append("• Паузы между фрагментами: ${pauses}\n")
            append("• Средняя энергия сигнала: ${String.format(locale, "%.1f", meanRms * 100)}%\n")
            append("• Пиковая энергия кадра: ${String.format(locale, "%.1f", peakRms * 100)}%\n")
            append("• Оценка высоты голоса: ")
            if (medianPitch > 0) append("${medianPitch.toInt()} Гц (очень приблизительно)\n")
            else append("не удалось надёжно оценить\n")
            if (pitchRange > 0) append("• Разброс высоты в записи: около ${pitchRange.toInt()} Гц\n")
            append("\n")
            append("Что это значит\n")
            append("Это описание акустики, а не распознавание причины. Высота и громкость зависят от расстояния, положения телефона, возраста и индивидуального голоса ребёнка. Нельзя заключать, что ребёнок голоден, испытывает боль, хочет спать или здоров, только по этой записи.\n\n")
            append("Практически: проверьте дыхание, температуру, подгузник, голод, отрыжку, комфорт и признаки боли. Если плач необычный или вас что-то тревожит — свяжитесь с педиатром.")
        }
        return Analysis(report, waveform)
    }

    private fun classifySound(audio: ShortArray): String {
        return try {
            val modelBytes = assets.open("yamnet.tflite").use { it.readBytes() }
            val modelBuffer = ByteBuffer.allocateDirect(modelBytes.size).order(ByteOrder.nativeOrder())
            modelBuffer.put(modelBytes)
            modelBuffer.rewind()
            val interpreter = Interpreter(modelBuffer)
            try {
                val inputSize = 15600
                val hop = 7800
                val totals = FloatArray(521)
                var windows = 0
                var offset = 0
                while (offset + inputSize <= audio.size) {
                    val input = FloatArray(inputSize) { i -> audio[offset + i].toFloat() / 32768f }
                    val output = Array(1) { FloatArray(521) }
                    interpreter.run(input, output)
                    for (i in 0 until 521) totals[i] += output[0][i]
                    windows++
                    offset += hop
                }
                if (windows == 0) return "Модель не получила достаточно звука для классификации."
                val labels = assets.open("yamnet_class_map.csv").bufferedReader().useLines { it.drop(1).map { line -> line.substringAfter(',').substringAfter(',').trim().removeSurrounding("\"") }.toList() }
                val ranked = totals.indices.filter { it < labels.size }.map { it to (totals[it] / windows) }.sortedByDescending { it.second }.take(5)
                val translations = mapOf("Baby cry, infant cry" to "Плач младенца", "Crying, sobbing" to "Плач, рыдания", "Whimper" to "Хныканье", "Wail, moan" to "Громкий плач / стон", "Speech" to "Речь", "Child speech, kid speaking" to "Детская речь", "Conversation" to "Разговор", "Babbling" to "Лепет", "Baby laughter" to "Смех младенца", "Breathing" to "Дыхание", "Cough" to "Кашель", "Sneeze" to "Чихание", "Music" to "Музыка", "Silence" to "Тишина")
                val topLabel = ranked.firstOrNull()?.let { labels[it.first] }.orEmpty()
                buildString {
                    append("РАСПОЗНАВАНИЕ ЗВУКА · YAMNet\n")
                    if (topLabel == "Baby cry, infant cry" || topLabel == "Crying, sobbing" || topLabel == "Whimper" || topLabel == "Wail, moan") append("Модель выделила плач/хныканье среди похожих классов звука. Это предварительная оценка, не диагноз.\n") else append("Уверенного распознавания плача на первом месте нет. Ниже — наиболее похожие классы.\n")
                    ranked.forEach { (index, score) -> val label = labels[index]; append("• " + (translations[label] ?: label) + " — " + String.format(Locale("ru", "RU"), "%.3f", score) + "\n") }
                    append("Оценки модели не являются вероятностями и могут ошибаться в бытовом шуме.")
                }
            } finally { interpreter.close() }
        } catch (e: Exception) { "РАСПОЗНАВАНИЕ ЗВУКА\nМодель пока недоступна: " + (e.message ?: "ошибка загрузки") + ". Проверьте комплектность APK." }
    }

    private fun estimatePitch(audio: ShortArray, offset: Int, size: Int): Pair<Double, Double> {
        val minLag = sampleRate / 500
        val maxLag = sampleRate / 70
        var bestLag = 0
        var best = 0.0
        for (lag in minLag..maxLag) {
            var cross = 0.0
            var left = 0.0
            var right = 0.0
            for (i in 0 until size - lag step 2) {
                val a = audio[offset + i].toDouble()
                val b = audio[offset + i + lag].toDouble()
                cross += a * b
                left += a * a
                right += b * b
            }
            val score = if (left > 0 && right > 0) cross / sqrt(left * right) else 0.0
            if (score > best) {
                best = score
                bestLag = lag
            }
        }
        return if (bestLag > 0 && best > 0.35) sampleRate.toDouble() / bestLag to best else 0.0 to best
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequest && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) beginRecording()
        else Toast.makeText(this, "Для анализа необходимо разрешение на микрофон.", Toast.LENGTH_LONG).show()
    }
}

private class WaveformView(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var levels: List<Float> = emptyList()

    fun setLevels(values: List<Float>) {
        levels = values
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val center = height / 2f
        paint.color = 0xFFE8D9E1.toInt()
        paint.strokeWidth = 2f
        canvas.drawLine(0f, center, width.toFloat(), center, paint)
        if (levels.isEmpty()) {
            paint.color = 0xFF9B8291.toInt()
            paint.textSize = 30f
            canvas.drawText("Здесь появится форма сигнала", 8f, center - 12f, paint)
            return
        }
        paint.color = 0xFF9A5C7C.toInt()
        paint.strokeWidth = max(2f, width / levels.size.toFloat() * 0.55f)
        val step = width.toFloat() / levels.size
        levels.forEachIndexed { index, level ->
            val half = max(2f, level * (height * 0.43f))
            val x = index * step + step / 2f
            canvas.drawLine(x, center - half, x, center + half, paint)
        }
    }
}
