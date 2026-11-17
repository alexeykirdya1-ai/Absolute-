package com.absolute.browser.ai

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.*
import com.absolute.browser.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class AbsolyAiDialog(
    private val activity: Activity,
    private val initialQuery: String = "",
    private val pageTitle: String = "",
    private val pageUrl: String = "",
    private val pageText: String = ""
) : TextToSpeech.OnInitListener {

    private var dialog: Dialog? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    private lateinit var tvAnswer: TextView
    private lateinit var etPrompt: EditText
    private lateinit var btnSend: ImageButton
    private lateinit var btnSpeak: ImageButton
    private lateinit var progressBar: ProgressBar

    fun show() {
        tts = TextToSpeech(activity, this)

        dialog = Dialog(activity, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            window?.setGravity(Gravity.BOTTOM)
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
            background = createDialogBackground()
        }

        // Header: Logo & Title
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 16)
        }

        val tvTitle = TextView(activity).apply {
            text = "✨ Absoly AI"
            textSize = 18f
            setTextColor(Color.parseColor("#38BDF8"))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnClose = TextView(activity).apply {
            text = "✕"
            textSize = 18f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(16, 8, 16, 8)
            setOnClickListener {
                stopTts()
                dialog?.dismiss()
            }
        }

        header.addView(tvTitle)
        header.addView(btnClose)
        root.addView(header)

        // Subtitle page context info
        if (pageTitle.isNotBlank()) {
            val tvPageCtx = TextView(activity).apply {
                text = "📄 Страница: $pageTitle"
                textSize = 12f
                setTextColor(Color.parseColor("#94A3B8"))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, 0, 0, 16)
            }
            root.addView(tvPageCtx)
        }

        // Answer area inside a ScrollView
        val scrollView = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                400
            )
            background = createCardBackground()
            setPadding(24, 24, 24, 24)
        }

        val answerBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }

        tvAnswer = TextView(activity).apply {
            text = if (initialQuery.isBlank()) "Привет! Я ИИ-помощник Absoly. Чем могу помочь с этой страницей?" else "Анализирую запрос..."
            textSize = 14f
            setTextColor(Color.parseColor("#F8FAFC"))
            setLineSpacing(6f, 1f)
        }

        progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleSmall).apply {
            visibility = View.GONE
        }

        answerBox.addView(tvAnswer)
        answerBox.addView(progressBar)
        scrollView.addView(answerBox)
        root.addView(scrollView)

        // Quick prompt chips
        val chipsScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, 16, 0, 16)
        }
        val chipsLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val chips = listOf(
            "📄 Краткая суть" to "Сделай краткую суть этой страницы в 3-5 тезисах.",
            "💡 Простыми словами" to "Объясни содержание этой страницы простыми словами.",
            "✍️ Решить тест / задачу" to "Найди решения и ответы на задачи или тесты на этой странице.",
            "🌐 Найти в сети" to "Найди свежую информацию по теме страницы в интернете."
        )

        chips.forEach { (label, prompt) ->
            val chipBtn = TextView(activity).apply {
                text = label
                textSize = 12f
                setTextColor(Color.parseColor("#38BDF8"))
                background = createChipBackground()
                setPadding(20, 10, 20, 10)
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                params.setMargins(0, 0, 12, 0)
                layoutParams = params
                setOnClickListener {
                    sendQuery(prompt)
                }
            }
            chipsLayout.addView(chipBtn)
        }
        chipsScroll.addView(chipsLayout)
        root.addView(chipsScroll)

        // Input Bar
        val inputRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        etPrompt = EditText(activity).apply {
            hint = "Спросить ИИ-помощника Absoly..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 14f
            background = createInputBackground()
            setPadding(24, 16, 24, 16)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            if (initialQuery.isNotBlank()) setText(initialQuery)
        }

        btnSpeak = ImageButton(activity).apply {
            setImageResource(android.R.drawable.ic_lock_silent_mode_off)
            background = null
            setPadding(12, 12, 12, 12)
            setOnClickListener {
                speakAnswer()
            }
        }

        btnSend = ImageButton(activity).apply {
            setImageResource(android.R.drawable.ic_menu_send)
            background = null
            setPadding(12, 12, 12, 12)
            setOnClickListener {
                val text = etPrompt.text.toString().trim()
                if (text.isNotBlank()) {
                    sendQuery(text)
                }
            }
        }

        inputRow.addView(etPrompt)
        inputRow.addView(btnSpeak)
        inputRow.addView(btnSend)
        root.addView(inputRow)

        dialog?.setContentView(root)
        dialog?.show()

        if (initialQuery.isNotBlank()) {
            sendQuery(initialQuery)
        }
    }

    private fun sendQuery(prompt: String) {
        tvAnswer.text = "Анализирую..."
        progressBar.visibility = View.VISIBLE

        CoroutineScope(Dispatchers.IO).launch {
            val responseText = queryPollinationsAi(prompt, pageTitle, pageUrl, pageText)
            withContext(Dispatchers.Main) {
                progressBar.visibility = View.GONE
                tvAnswer.text = responseText
            }
        }
    }

    private fun queryPollinationsAi(prompt: String, title: String, url: String, text: String): String {
        return try {
            val conn = URL("https://text.pollinations.ai/openai").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.doOutput = true

            val systemPrompt = "Ты — ИИ-помощник Absoly в приватном браузере Absolute. Отвечай кратко, четко, вежливо на русском языке. Заголовок страницы: '$title'. Адрес: '$url'. Текст страницы: '${text.take(3000)}'."

            val messages = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", prompt)
                })
            }

            val body = JSONObject().apply {
                put("model", "openai-fast")
                put("messages", messages)
                put("max_tokens", 800)
            }

            conn.outputStream.use { os ->
                os.write(body.toString().toByteArray(Charsets.UTF_8))
            }

            if (conn.responseCode == 200) {
                val resp = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(resp)
                val choices = json.optJSONArray("choices")
                if (choices != null && choices.length() > 0) {
                    val message = choices.getJSONObject(0).optJSONObject("message")
                    return message?.optString("content") ?: "Не удалось получить ответ от ИИ."
                }
            }
            "Не удалось подключиться к серверу ИИ. Попробуйте снова позже."
        } catch (e: Exception) {
            "Ошибка: ${e.localizedMessage ?: "Ошибка сети"}"
        }
    }

    private fun speakAnswer() {
        if (isTtsReady && tts != null) {
            val text = tvAnswer.text.toString()
            if (text.isNotBlank() && !text.startsWith("Анализирую")) {
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "AbsolyTTS")
            }
        }
    }

    private fun stopTts() {
        if (tts != null) {
            tts?.stop()
            tts?.shutdown()
            tts = null
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("ru"))
            if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                isTtsReady = true
            }
        }
    }

    private fun createDialogBackground() = android.graphics.drawable.GradientDrawable().apply {
        setColor(Color.parseColor("#0F172A"))
        cornerRadii = floatArrayOf(40f, 40f, 40f, 40f, 0f, 0f, 0f, 0f)
        setStroke(2, Color.parseColor("#1E293B"))
    }

    private fun createCardBackground() = android.graphics.drawable.GradientDrawable().apply {
        setColor(Color.parseColor("#1E293B"))
        cornerRadius = 24f
    }

    private fun createChipBackground() = android.graphics.drawable.GradientDrawable().apply {
        setColor(Color.parseColor("#0F2744"))
        cornerRadius = 32f
        setStroke(2, Color.parseColor("#38BDF8"))
    }

    private fun createInputBackground() = android.graphics.drawable.GradientDrawable().apply {
        setColor(Color.parseColor("#1E293B"))
        cornerRadius = 28f
        setStroke(2, Color.parseColor("#334155"))
    }
}
