package com.example.advoice

import com.example.advoice.R // Import R explicitly as package changed
import android.content.ContentValues
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.util.Log
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.*

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var tts: TextToSpeech
    private lateinit var etMessage: EditText
    private lateinit var spFileName: Spinner
    private lateinit var btnGenerate: Button
    private lateinit var btnPlay: Button
    private lateinit var btnStop: Button
    private lateinit var btnUpload: Button
    private lateinit var btnDiscard: Button
    private lateinit var btnSave: Button
    private lateinit var btnClose: Button // Add this
    private lateinit var btnHelp: ImageView
    private lateinit var tvStatus: TextView
    private lateinit var previewLayout: LinearLayout

    private var mediaPlayer: MediaPlayer? = null
    private var rawWavPath: String? = null
    private var convertedWavPath: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Initialize UI
        etMessage = findViewById(R.id.etMessage)
        spFileName = findViewById(R.id.spFileName)
        btnGenerate = findViewById(R.id.btnGenerate)
        btnPlay = findViewById(R.id.btnPlay)
        btnStop = findViewById(R.id.btnStop)
        btnUpload = findViewById(R.id.btnUpload)
        btnDiscard = findViewById(R.id.btnDiscard)
        btnSave = findViewById(R.id.btnSave)
        btnClose = findViewById(R.id.btnClose) // Find it by ID
        btnHelp = findViewById(R.id.btnHelp)
        tvStatus = findViewById(R.id.tvStatus)
        previewLayout = findViewById(R.id.previewLayout)

        // Setup Spinner 1-8
        val options = arrayOf("1", "2", "3", "4", "5", "6", "7", "8")
        spFileName.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, options)

        tts = TextToSpeech(this, this)

        btnGenerate.setOnClickListener {
            val text = etMessage.text.toString()
            if (text.isNotEmpty()) {
                hideKeyboard()
                generateAudio(text)
            }
        }

        btnPlay.setOnClickListener {
            convertedWavPath?.let { playPreview(it) }
        }

        btnStop.setOnClickListener {
            stopPreview()
        }

        btnUpload.setOnClickListener {
            if (convertedWavPath != null) {
                // Directly upload assuming connection exists
                tvStatus.text = getString(R.string.connected_uploading)
                performUpload()
            } else {
                Toast.makeText(this, getString(R.string.please_generate_audio), Toast.LENGTH_SHORT).show()
            }
        }

        btnDiscard.setOnClickListener {
            resetUI()
        }

        btnSave.setOnClickListener {
            if (convertedWavPath != null) {
                saveToDownloads()
            } else {
                Toast.makeText(this, getString(R.string.please_generate_audio), Toast.LENGTH_SHORT).show()
            }
        }

        // Close App logic
        btnClose.setOnClickListener {
            finishAffinity() 
        }

        // Help Button Logic
        btnHelp.setOnClickListener {
            showHelpDialog()
        }
    }

    private fun showHelpDialog() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.help_title))
            .setMessage(getString(R.string.help_message))
            .setPositiveButton(getString(R.string.close)) { dialog, _ ->
                dialog.dismiss()
            }
            .create()
            .show()
    }

    // --- 1. TTS Generation ---
    private fun generateAudio(text: String) {
        tvStatus.text = getString(R.string.generating_audio)
        val tempFile = File(externalCacheDir, "temp_raw.wav")
        rawWavPath = tempFile.absolutePath

        val params = Bundle()
        params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "ID")

        tts.synthesizeToFile(text, params, tempFile, "ID")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.Builder().setLanguage("hi").setRegion("IN").build() // Default to Hindi

            tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    runOnUiThread { processTo8Bit8000Hz() }
                }
                
                @Deprecated("Deprecated in Java")
                @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                override fun onError(utteranceId: String?) {
                    runOnUiThread { tvStatus.text = getString(R.string.tts_error) }
                }
            })
        }
    }

    // --- 2. Conversion & 45s Looping ---
    private fun processTo8Bit8000Hz() {
        val inputFile = File(rawWavPath ?: return)
        val outputFile = File(externalCacheDir, "sim800.wav")
        convertedWavPath = outputFile.absolutePath

        try {
            val data = inputFile.readBytes()
            // Detect Source Sample Rate (Bytes 24-27)
            val sourceRate = (data[24].toInt() and 0xff) or ((data[25].toInt() and 0xff) shl 8) or
                    ((data[26].toInt() and 0xff) shl 16) or ((data[27].toInt() and 0xff) shl 24)

            val targetRate = 8000
            val sampleStep = (sourceRate / targetRate).coerceAtLeast(1)
            val rawPcm = data.copyOfRange(44, data.size)

            // Convert to 8-bit mono
            val singlePass = mutableListOf<Byte>()
            for (i in 0 until rawPcm.size - 1 step (2 * sampleStep)) {
                val sample16 = (rawPcm[i+1].toInt() shl 8) or (rawPcm[i].toInt() and 0xff)
                singlePass.add(((sample16 + 32768) shr 8).toByte())
            }

            // Loop to reach 45 seconds (360,000 bytes at 8kHz)
            val targetSize = 45 * targetRate
            val finalPcm = mutableListOf<Byte>()
            if (singlePass.isNotEmpty()) {
                while (finalPcm.size < targetSize) {
                    finalPcm.addAll(singlePass)
                }
            }

            val outStream = FileOutputStream(outputFile)
            writeWavHeader(outStream, finalPcm.size)
            outStream.write(finalPcm.toByteArray())
            outStream.close()

            tvStatus.text = getString(R.string.ready_looped_audio)
            previewLayout.visibility = View.VISIBLE
        } catch (e: Exception) {
            tvStatus.text = getString(R.string.conversion_failed, e.message)
        }
    }

    // --- 3. Upload Logic ---
    private fun performUpload() {
        Thread {
            try {
                val selectedPos = spFileName.selectedItemPosition
                val fileName = if (selectedPos == 0) "voice.wav" else "voice$selectedPos.wav"
                val file = File(convertedWavPath!!)
                
                // Use standard HttpURLConnection (uses default network route)
                val url = URL("http://192.168.4.1/upload")
                val connection = url.openConnection() as HttpURLConnection
                val boundary = "Boundary-" + System.currentTimeMillis()
                
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.doInput = true
                connection.useCaches = false
                connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                // connection.connect() // Implicit

                val outputStream = connection.outputStream
                val writer = PrintWriter(OutputStreamWriter(outputStream, "UTF-8"), true)

                // Part: "name" (file)
                writer.append("--$boundary").append("\r\n")
                writer.append("Content-Disposition: form-data; name=\"name\"; filename=\"$fileName\"").append("\r\n")
                writer.append("Content-Type: audio/wav").append("\r\n")
                writer.append("\r\n")
                writer.flush()

                // File Data
                val inputStream = FileInputStream(file)
                val buffer = ByteArray(4096)
                var bytesRead: Int
                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    outputStream.write(buffer, 0, bytesRead)
                }
                outputStream.flush()
                inputStream.close()

                // End of multipart
                writer.append("\r\n")
                writer.append("--$boundary--").append("\r\n")
                writer.close()

                // Get Response
                val responseCode = connection.responseCode
                val responseMsg = connection.responseMessage
                
                runOnUiThread {
                    if (responseCode in 200..299) {
                        tvStatus.text = getString(R.string.upload_success, fileName)
                    } else {
                        tvStatus.text = "Upload Error: $responseCode $responseMsg"
                    }
                }

            } catch (e: Exception) {
                e.printStackTrace()
                runOnUiThread { tvStatus.text = getString(R.string.upload_failed) + ": " + e.message }
            }
        }.start()
    }

    // --- 4. Downloads Saving Logic ---
    private fun saveToDownloads() {
        val srcFile = File(convertedWavPath ?: return)
        val selectedPos = spFileName.selectedItemPosition
        val fileName = if (selectedPos == 0) "voice.wav" else "voice$selectedPos.wav"

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Android 10+ (Scoped Storage)
                val contentResolver = contentResolver
                
                // Check if file already exists in MediaStore and delete it
                val projection = arrayOf(MediaStore.MediaColumns._ID)
                val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?"
                val selectionArgs = arrayOf(fileName, Environment.DIRECTORY_DOWNLOADS + "/")

                val cursor = contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    null
                )

                if (cursor != null && cursor.moveToFirst()) {
                    // File exists, delete it
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
                    val deleteUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI.buildUpon().appendPath(id.toString()).build()
                    contentResolver.delete(deleteUri, null, null)
                }
                cursor?.close()

                // Create new file entry
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri).use { output ->
                        FileInputStream(srcFile).use { input ->
                            input.copyTo(output!!)
                        }
                    }
                    Toast.makeText(this, "Saved to Downloads", Toast.LENGTH_SHORT).show()
                }
            } else {
                // For Android < 10, simple copy to Downloads directory
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val destFile = File(downloadsDir, fileName)
                // overwrite = true handles deletion if exists
                srcFile.copyTo(destFile, overwrite = true)
                Toast.makeText(this, "Saved to Downloads", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Save Failed: ${e.message}", Toast.LENGTH_SHORT).show()
            Log.e("SaveError", "Failed to save file", e)
        }
    }

    // --- 5. Utilities ---
    private fun writeWavHeader(out: FileOutputStream, dataSize: Int) {
        val channels: Short = 1
        val rate = 8000
        val bits = 8
        val totalSize = dataSize + 36
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[4] = (totalSize and 0xff).toByte(); header[5] = (totalSize shr 8 and 0xff).toByte()
        header[6] = (totalSize shr 16 and 0xff).toByte(); header[7] = (totalSize shr 24 and 0xff).toByte()
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16; header[20] = 1; header[22] = channels.toByte()
        header[24] = (rate and 0xff).toByte(); header[25] = (rate shr 8 and 0xff).toByte()
        header[26] = 0; header[27] = 0
        header[32] = (channels * bits / 8).toByte(); header[34] = bits.toByte()
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        header[40] = (dataSize and 0xff).toByte(); header[41] = (dataSize shr 8 and 0xff).toByte()
        header[42] = (dataSize shr 16 and 0xff).toByte(); header[43] = (dataSize shr 24 and 0xff).toByte()
        out.write(header)
    }

    private fun hideKeyboard() {
        val view = this.currentFocus
        if (view != null) {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }

    private fun playPreview(path: String) {
        stopPreview()
        mediaPlayer = MediaPlayer().apply {
            setDataSource(path)
            prepare()
            start()
        }
    }

    private fun stopPreview() {
        mediaPlayer?.let { if (it.isPlaying) it.stop(); it.release() }
        mediaPlayer = null
    }

    private fun resetUI() {
        try {
            previewLayout.visibility = View.GONE
            etMessage.text.clear()
            spFileName.setSelection(0)
            stopPreview()
            tvStatus.text = getString(R.string.ready)
            if (!rawWavPath.isNullOrEmpty()) File(rawWavPath!!).delete()
            if (!convertedWavPath.isNullOrEmpty()) File(convertedWavPath!!).delete()
        } catch (e: Exception) { e.printStackTrace() }
    }

    override fun onDestroy() {
        super.onDestroy()
        tts.stop(); tts.shutdown()
        stopPreview()
        File(externalCacheDir, "saved_audio").deleteRecursively()
    }
}