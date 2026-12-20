package com.example.digitalamharaauto

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var urlInput: EditText
    private lateinit var btnStart: Button
    private lateinit var txtStatus: TextView
    private lateinit var controlPanel: LinearLayout
    private lateinit var panelBody: LinearLayout
    private lateinit var codeLayout: LinearLayout
    private lateinit var edtAccessCode: EditText

    private var isRunning = false
    private var isLocked = false
    private var speedDelayMs = 1500L
    private val handler = Handler(Looper.getMainLooper())
    private var dY = 0f

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        urlInput = findViewById(R.id.urlInput)
        btnStart = findViewById(R.id.btnStart)
        txtStatus = findViewById(R.id.txtStatus)
        controlPanel = findViewById(R.id.controlPanel)
        panelBody = findViewById(R.id.panelBody)
        codeLayout = findViewById(R.id.codeLayout)
        edtAccessCode = findViewById(R.id.edtAccessCode)

        val prefs = getSharedPreferences("AI_PREFS", Context.MODE_PRIVATE)
        edtAccessCode.setText(prefs.getString("GEMINI_API_KEY", ""))

        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = WebViewClient()
        webView.loadUrl(urlInput.text.toString())

        findViewById<Button>(R.id.btnOpen).setOnClickListener {
            webView.loadUrl(urlInput.text.toString())
        }

        findViewById<Button>(R.id.btnSaveCode).setOnClickListener {
            val key = edtAccessCode.text.toString().trim()
            prefs.edit().putString("GEMINI_API_KEY", key).apply()
            Toast.makeText(this, "AI Access Code Saved!", Toast.LENGTH_SHORT).show()
            codeLayout.visibility = View.GONE
        }

        findViewById<Button>(R.id.btnMin).setOnClickListener {
            panelBody.visibility = if (panelBody.visibility == View.GONE) View.VISIBLE else View.GONE
        }

        btnStart.setOnClickListener {
            isRunning = !isRunning
            if (isRunning) {
                btnStart.text = "⏸ Stop"
                txtStatus.text = "● RUNNING"
                extractQuestionAndSolve()
            } else {
                btnStart.text = "▶ Start"
                txtStatus.text = "● Ready"
                handler.removeCallbacksAndMessages(null)
            }
        }

        findViewById<Button>(R.id.btnNormal).setOnClickListener { speedDelayMs = 4000L }
        findViewById<Button>(R.id.btnFast).setOnClickListener { speedDelayMs = 2000L }
        findViewById<Button>(R.id.btnTurbo).setOnClickListener { speedDelayMs = 900L }

        findViewById<Button>(R.id.btnNext).setOnClickListener { clickNextOnPage() }
        findViewById<Button>(R.id.btnBack).setOnClickListener { webView.goBack() }

        findViewById<Button>(R.id.btnCode).setOnClickListener {
            codeLayout.visibility = if (codeLayout.visibility == View.GONE) View.VISIBLE else View.GONE
        }

        findViewById<Button>(R.id.btnLock).setOnClickListener { btn ->
            isLocked = !isLocked
            (btn as Button).text = if (isLocked) "🔒" else "🔓"
        }

        findViewById<Button>(R.id.btnDrag).setOnTouchListener { _, event ->
            if (isLocked) return@setOnTouchListener true
            when (event.action) {
                MotionEvent.ACTION_DOWN -> dY = controlPanel.y - event.rawY
                MotionEvent.ACTION_MOVE -> controlPanel.y = event.rawY + dY
            }
            true
        }
    }

    private fun extractQuestionAndSolve() {
        if (!isRunning) return

        val apiKey = getSharedPreferences("AI_PREFS", Context.MODE_PRIVATE)
            .getString("GEMINI_API_KEY", "")?.trim() ?: ""

        if (apiKey.isEmpty()) {
            txtStatus.text = "● Enter Code First!"
            panelBody.visibility = View.VISIBLE
            codeLayout.visibility = View.VISIBLE
            isRunning = false
            btnStart.text = "▶ Start"
            return
        }

        val jsExtract = """
            (function() {
                var qEl = document.querySelector('.qtext');
                var qText = qEl ? qEl.innerText.trim() : '';
                var options = [];
                var radios = document.querySelectorAll('.answer input[type="radio"]');
                radios.forEach(function(r, idx) {
                    var label = r.closest('div') ? r.closest('div').innerText.trim() : ('Option ' + idx);
                    options.push(idx + ': ' + label);
                });
                return JSON.stringify({ question: qText, options: options });
            })();
        """.trimIndent()

        webView.evaluateJavascript(jsExtract) { result ->
            try {
                if (result == null || result == "null") {
                    handler.postDelayed({ extractQuestionAndSolve() }, 1500L)
                    return@evaluateJavascript
                }
                val cleanJson = result.trim().removeSurrounding("\"")
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
                val obj = JSONObject(cleanJson)
                val question = obj.optString("question", "")
                val optionsArr = obj.optJSONArray("options") ?: JSONArray()

                if (question.isNotEmpty() && optionsArr.length() > 0) {
                    txtStatus.text = "● AI Thinking..."
                    askGeminiForAnswer(apiKey, question, optionsArr)
                } else {
                    handler.postDelayed({ extractQuestionAndSolve() }, 1500L)
                }
            } catch (_: Exception) {
                handler.postDelayed({ extractQuestionAndSolve() }, 1500L)
            }
        }
    }

    private fun askGeminiForAnswer(apiKey: String, question: String, options: JSONArray) {
        thread {
            try {
                val prompt = buildString {
                    append("Read the following multiple-choice question and options. ")
                    append("Reply with ONLY the single integer index (0, 1, 2, or 3) of the correct option. No explanation.\n\n")
                    append("Question: $question\n")
                    for (i in 0 until options.length()) {
                        append("${options.getString(i)}\n")
                    }
                }

                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true

                val body = JSONObject().apply {
                    put("contents", JSONArray().apply {
                        put(JSONObject().apply {
                            put("parts", JSONArray().apply {
                                put(JSONObject().apply { put("text", prompt) })
                            })
                        })
                    })
                }

                OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
                val response = conn.inputStream.bufferedReader().readText()
                val jsonResp = JSONObject(response)
                val answerText = jsonResp.getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
                    .trim()

                val chosenIndex = Regex("\\d+").find(answerText)?.value?.toIntOrNull() ?: 0

                runOnUiThread {
                    if (isRunning) {
                        clickOptionAndNext(chosenIndex)
                    }
                }
            } catch (_: Exception) {
                runOnUiThread {
                    txtStatus.text = "● AI Error, retrying..."
                    handler.postDelayed({ extractQuestionAndSolve() }, 2000L)
                }
            }
        }
    }

    private fun clickOptionAndNext(index: Int) {
        val jsClick = """
            (function() {
                var radios = document.querySelectorAll('.answer input[type="radio"]');
                if (radios.length > $index) {
                    radios[$index].click();
                }
                setTimeout(function() {
                    var nextBtn = document.querySelector('input[name="next"], button.next, .mod_quiz-next-nav');
                    if (nextBtn) nextBtn.click();
                }, 400);
            })();
        """.trimIndent()

        webView.evaluateJavascript(jsClick, null)
        txtStatus.text = "● Answered #$index → Next"

        handler.postDelayed({ extractQuestionAndSolve() }, speedDelayMs + 1000L)
    }

    private fun clickNextOnPage() {
        webView.evaluateJavascript(
            "(function(){ var n = document.querySelector('input[name=\"next\"], .mod_quiz-next-nav'); if(n) n.click(); })();",
            null
        )
    }
}
