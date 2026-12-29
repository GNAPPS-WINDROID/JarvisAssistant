package com.example.jarvisassistant

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val engineExecutor = Executors.newSingleThreadExecutor()

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var attachedMediaUri: Uri? = null

    private lateinit var statusText: TextView
    private lateinit var chatLog: TextView
    private lateinit var chatScroll: ScrollView
    private lateinit var urlInput: EditText
    private lateinit var promptInput: EditText
    private lateinit var attachmentLabel: TextView

    private val importBackupLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            runBackgroundTask("Importing model from SD card/storage...") {
                ModelManager.importFromUri(this, uri) { done, _ ->
                    val mb = done / (1024 * 1024)
                    updateStatus("Importing: ${mb} MB")
                }
                initOfflineEngine()
            }
        }

    private val exportBackupLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri == null) return@registerForActivityResult
            runBackgroundTask("Exporting model backup...") {
                ModelManager.exportToUri(this, uri) { done, total ->
                    val mb = done / (1024 * 1024)
                    val totalMb = if (total > 0) "/${total / (1024 * 1024)} MB" else ""
                    updateStatus("Exporting backup: ${mb}${totalMb}")
                }
                updateStatus("Backup exported. Offline mode active.")
            }
        }

    private val pickMediaLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            attachedMediaUri = uri
            attachmentLabel.text = if (uri != null) {
                "Attached: ${uri.lastPathSegment ?: uri}"
            } else {
                "No media attached"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()

        if (ModelManager.isModelReady(this)) {
            initOfflineEngine()
        } else {
            statusText.text = "Gemma model not found. Download once or import from SD card."
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 48, 32, 32)
            setBackgroundColor(Color.parseColor("#131314"))
        }

        statusText = TextView(this).apply {
            setTextColor(Color.parseColor("#8AB4F8"))
            textSize = 14f
            setPadding(0, 0, 0, 16)
        }
        root.addView(statusText)

        // Setup / Download / Backup controls
        urlInput = EditText(this).apply {
            hint = "Paste Gemma .litertlm download URL (first-time only)"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }
        root.addView(urlInput)

        val modelActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val downloadBtn = Button(this).apply {
            text = "Download"
            setOnClickListener {
                val url = urlInput.text.toString().trim()
                if (url.isEmpty()) {
                    statusText.text = "Enter a valid model URL or tap Import SD."
                    return@setOnClickListener
                }
                runBackgroundTask("Downloading Gemma model...") {
                    ModelManager.downloadModel(this, url) { done, total ->
                        val mb = done / (1024 * 1024)
                        val totalMb = if (total > 0) "/${total / (1024 * 1024)} MB" else ""
                        updateStatus("Downloading: ${mb}${totalMb}")
                    }
                    initOfflineEngine()
                }
            }
        }
        val importBtn = Button(this).apply {
            text = "Import SD"
            setOnClickListener { importBackupLauncher.launch(arrayOf("*/*")) }
        }
        val exportBtn = Button(this).apply {
            text = "Backup SD"
            setOnClickListener { exportBackupLauncher.launch(ModelManager.MODEL_FILENAME) }
        }
        modelActions.addView(downloadBtn)
        modelActions.addView(importBtn)
        modelActions.addView(exportBtn)
        root.addView(modelActions)

        // Chat history
        chatLog = TextView(this).apply {
            setTextColor(Color.parseColor("#E3E3E3"))
            textSize = 15f
            text = "Ready for offline chat once Gemma is loaded.\n"
        }
        chatScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(chatLog)
        }
        root.addView(chatScroll)

        attachmentLabel = TextView(this).apply {
            text = "No media attached"
            setTextColor(Color.LTGRAY)
            textSize = 12f
            setPadding(0, 8, 0, 8)
        }
        root.addView(attachmentLabel)

        val attachBtn = Button(this).apply {
            text = "Attach Image / Audio / Video"
            setOnClickListener {
                pickMediaLauncher.launch(arrayOf("image/*", "audio/*", "video/*"))
            }
        }
        root.addView(attachBtn)

        val inputRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        promptInput = EditText(this).apply {
            hint = "Ask offline..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sendBtn = Button(this).apply {
            text = "Send"
            setOnClickListener { sendOfflineQuery() }
        }
        inputRow.addView(promptInput)
        inputRow.addView(sendBtn)
        root.addView(inputRow)

        setContentView(root)
    }

    private fun runBackgroundTask(startMsg: String, block: suspend () -> Unit) {
        updateStatus(startMsg)
        uiScope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: Exception) {
                updateStatus("Error: ${e.message ?: "Operation failed"}")
            }
        }
    }

    private fun initOfflineEngine() {
        val modelPath = ModelManager.getModelFile(this).absolutePath
        updateStatus("Loading local Gemma model (offline)...")
        engineExecutor.execute {
            try {
                closeEngineLocked()
                val config = EngineConfig(
                    modelPath = modelPath,
                    cacheDir = cacheDir.absolutePath
                )
                val newEngine = Engine(config)
                newEngine.initialize()
                val newConv = newEngine.createConversation()

                engine = newEngine
                conversation = newConv
                updateStatus("Offline ready: ${ModelManager.MODEL_FILENAME}")
            } catch (e: Exception) {
                updateStatus("Model load failed: ${e.message}")
            }
        }
    }

    private fun sendOfflineQuery() {
        val prompt = promptInput.text.toString().trim()
        if (prompt.isEmpty()) return
        val activeConv = conversation
        if (activeConv == null) {
            statusText.text = "Model is not loaded yet. Download or import from SD first."
            return
        }

        val mediaNote = attachedMediaUri?.let { " [media attached: ${it.lastPathSegment ?: it}]" } ?: ""
        appendChat("\nYou$mediaNote: $prompt\nJarvis: ")
        promptInput.setText("")
        attachedMediaUri = null
        attachmentLabel.text = "No media attached"

        engineExecutor.execute {
            try {
                // Strict offline path: no network calls are made here.
                val response = activeConv.sendMessage(prompt)
                appendChat(response.toString() + "\n")
            } catch (e: Exception) {
                appendChat("\n[Error: ${e.message}]\n")
            }
        }
    }

    private fun appendChat(text: String) {
        uiScope.post {
            chatLog.append(text)
            chatScroll.post { chatScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private fun updateStatus(message: String) {
        uiScope.post { statusText.text = message }
    }

    private fun closeEngineLocked() {
        try { conversation?.close() } catch (_: Exception) {}
        conversation = null
        try { engine?.close() } catch (_: Exception) {}
        engine = null
    }

    override fun onDestroy() {
        super.onDestroy()
        uiScope.cancel()
        engineExecutor.execute {
            closeEngineLocked()
            engineExecutor.shutdown()
        }
    }
}
