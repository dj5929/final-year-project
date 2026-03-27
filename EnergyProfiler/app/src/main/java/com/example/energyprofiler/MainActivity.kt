package com.example.energyprofiler

import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.CountDownTimer
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.example.energyprofiler.databinding.ActivityMainBinding
import kotlinx.coroutines.Runnable
import org.json.JSONException
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.support.common.ops.NormalizeOp
import org.tensorflow.lite.support.image.ImageProcessor
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.support.image.ops.ResizeOp
import org.tensorflow.lite.support.metadata.MetadataExtractor
import org.tensorflow.lite.support.model.Model
import org.tensorflow.lite.support.tensorbuffer.TensorBuffer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.Calendar
import java.util.Timer
import java.util.TimerTask
import kotlin.math.roundToInt


class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var progress: Int = 0
    private lateinit var batteryReader: Intent
    private lateinit var batterManager: BatteryManager
    private lateinit var interpreter: Interpreter
    private var currentReadings: Int = 0
    private var currentAverage: Float = 0.0f
    private var idlePower: Float = 0.0f
    private var checkedIdlePower: Boolean = false
    private var runTask: Boolean = false
    private var resultLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                try {
                    result.data?.data?.also { uri ->

                        val compatList = CompatibilityList()
                        var runType = ""
                        val options = Interpreter.Options().apply {
                            if (compatList.isDelegateSupportedOnThisDevice) {
                                val delegateOptions = compatList.bestOptionsForThisDevice
                                runType = "GPU"
                                this.addDelegate(GpuDelegate(delegateOptions))
                            } else {
                                runType = "4 Threads"
                                this.setNumThreads(4)
                            }
                        }

                        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        val file = File(filesDir, "model.tflite")
                        FileOutputStream(file).use { it.write(bytes) }
                        interpreter = Interpreter(file, options)
                        val t = MetadataExtractor(bytes?.let { ByteBuffer.wrap(it) })
                        val modelDetails = "${t.modelMetadata.name()} : $runType"
                        binding.textModelName.text = modelDetails
                        binding.layoutInference.visibility = View.VISIBLE
                    }
                    binding.buttonInference.isEnabled = true
                    binding.buttonIdlePower.isEnabled = true
                } catch (e: Exception) {
                    Log.e("Err", e.toString())
                    Toast.makeText(applicationContext, e.toString(), Toast.LENGTH_LONG).show()
                }
            }
        }

    fun getDeviceName(): String {
        val manufacturer = Build.MANUFACTURER
        val model = Build.MODEL
        return if (model.startsWith(manufacturer)) {
            capitalize(model)
        } else {
            capitalize(manufacturer) + " " + model
        }
    }


    private fun capitalize(s: String?): String {
        if (s.isNullOrEmpty()) {
            return ""
        }
        val first = s[0]
        return if (Character.isUpperCase(first)) {
            s
        } else {
            first.uppercaseChar().toString() + s.substring(1)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        binding.buttonInference.isEnabled = false
        binding.buttonIdlePower.isEnabled = false
        setContentView(binding.root)
        batterManager = this.getSystemService(BATTERY_SERVICE) as BatteryManager
        batteryReader = this.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))!!
        binding.buttonSelectModel.setOnClickListener {
            loadModel()
        }
        binding.buttonIdlePower.setOnClickListener {
            checkIdlePower()
        }
        binding.buttonInference.setOnClickListener {
            if (checkedIdlePower) {
                runInference()
            } else {
                Toast.makeText(this, "Check Idle Power!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setAlertButtonDialog(details: JSONObject) {
        Thread(Runnable {
            runOnUiThread {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Finished Runnning Model")
                    .setMessage("${details.toString(2)}\n Click OK To send data via WhatsApp")
                    .setPositiveButton(
                        "OK"
                    ) { dialog, which ->
                        try {
                            sendWhatsAppMessage(details.toString(2))
                        } catch (e: JSONException) {
                            e.printStackTrace()
                        }
                    }

                    .setNegativeButton("Cancel", null)
                    .show()
                return@runOnUiThread
            }
        }).start()
    }

    private fun toggleButtonState(state: Boolean) {
        Thread(Runnable {
            runOnUiThread {
                binding.buttonIdlePower.isEnabled = state
                binding.buttonInference.isEnabled = state
                binding.buttonSelectModel.isEnabled = state
                return@runOnUiThread
            }
        }).start()
    }

    private fun changeAppStateInfo(stateInfo: String) {
        Thread(Runnable {
            runOnUiThread {
                binding.textAppStateInfo.text = stateInfo
                return@runOnUiThread
            }
        }).start()
    }

    private fun checkIdlePower() {
        binding.buttonIdlePower.isEnabled = false
        binding.buttonInference.isEnabled = false
        binding.buttonSelectModel.isEnabled = false
        currentAverage = 0.0f
        currentReadings = 0
        runTask = true
        getCurrents()
        object : CountDownTimer(11000, 1000) {
            override fun onFinish() {
                binding.buttonIdlePower.isEnabled = true
                binding.buttonInference.isEnabled = true
                binding.buttonSelectModel.isEnabled = true
                changeAppStateInfo("")
                runTask = false
                val vol: Float =
                    batteryReader.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) / 1000.0f
                idlePower = currentAverage * vol / (1000.0f)
                checkedIdlePower = true
                Toast.makeText(
                    applicationContext, "Completed Idle Power Calculation!", Toast.LENGTH_SHORT
                ).show()
                Log.d("IdlePower", java.lang.String.valueOf(idlePower))
            }

            override fun onTick(millisUntilFinished: Long) {
                val res = StringBuilder("Checking Idle Power ")
                Log.i("F", (millisUntilFinished / 1000F).roundToInt().toString())
                for (i in 0..2 - ((millisUntilFinished / 1000F).roundToInt() % 3)) res.append(".")
                changeAppStateInfo(res.toString())
            }
        }.start()
    }

    private fun loadModel() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "*/*"
        }
        resultLauncher.launch(intent)
    }

    private fun runInference() {

        val inference = Thread(Runnable {
            run {
                try {

                    val startTime: Long = Calendar.getInstance().getTimeInMillis()

                    currentAverage = 0.0F
                    currentReadings = 0

                    runTask = true

                    val volBef = batteryReader.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)

                    getCurrents()
                    changeAppStateInfo("Running Inference!")

                    toggleButtonState(false)

                    val imageShape = interpreter.getInputTensor(0).shape()
                    val imageSizeX = imageShape[1]
                    val imageSizeY = imageShape[2]
                    val imageDataType = interpreter.getInputTensor(0).dataType()
                    val probabilityShape = interpreter.getOutputTensor(0).shape()
                    val probabilityDataType = interpreter.getOutputTensor(0).dataType()
                    val output = TensorBuffer.createFixedSize(probabilityShape, probabilityDataType)
                    val imageInputBuffer = TensorImage(imageDataType)
                    val compatList = CompatibilityList()
                    val options = if (compatList.isDelegateSupportedOnThisDevice) {
                        // if the device has a supported GPU, add the GPU delegate
                        Model.Options.Builder().setDevice(Model.Device.GPU).build()
                    } else {
                        // if the GPU is not supported, run on 4 threads
                        Model.Options.Builder().setNumThreads(4).build()
                    }
                    for (i in 0..499) {
                        progress = ((i + 1) * 100) / 500
                        val img = assets.open("imgs/$i.png").use(BitmapFactory::decodeStream)
                        imageInputBuffer.load(img)
                        val input = ImageProcessor.Builder().add(
                            ResizeOp(
                                imageSizeY, imageSizeX, ResizeOp.ResizeMethod.BILINEAR
                            )
                        ).add(NormalizeOp(0.0f, 0.1f)).build().process(imageInputBuffer)
                        interpreter.run(input.buffer, output.buffer.rewind())
                    }
                    val endTime: Long = Calendar.getInstance().getTimeInMillis()
                    val totalTime = ((endTime - startTime) / (60 * 1000.0)).toFloat()
                    val volAft: Int = batteryReader.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
                    val vol: Float = (volBef + volAft) / (2000.0f)
                    val powerUsed: Float = currentAverage * vol / 1000
                    val details = JSONObject()
                    details.put("phoneName", getDeviceName())
                    details.put("idlePower", idlePower)
                    details.put("timeTaken", totalTime)
                    details.put("powerUsed", powerUsed)
                    details.put("phoneVoltage", vol)
                    Log.i("Details", details.toString(2))
                    setAlertButtonDialog(details)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                progress = 101
                runTask = false
                checkedIdlePower = false
                changeAppStateInfo("")
                toggleButtonState(true)
                return@run
            }
        })
        inference.start()
    }


    private fun getCurrents() {
        val timer = Timer()

        timer.schedule(object : TimerTask() {
            override fun run() {
                if (runTask) {
                    val currentNow: Long =
                        batterManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                    currentAverage =
                        ((currentAverage * currentReadings + currentNow) * 1.0f / (currentReadings + 1))
                    currentReadings += 1
                } else {
                    timer.cancel()
                    timer.purge()
                }
            }
        }, 0, 1000)
    }

    private fun sendWhatsAppMessage(text: String?) {

        try {
            Log.d("Sending Message", text!!)
            val i = Intent(Intent.ACTION_SEND)
            i.setType("text/plain")
            i.setPackage("com.whatsapp")
            i.putExtra(Intent.EXTRA_TEXT, text)
            startActivity(Intent.createChooser(i, "Share using"))
        } catch (e: PackageManager.NameNotFoundException) {
            Toast.makeText(this, "WhatsApp is not installed on device.", Toast.LENGTH_SHORT)
                .show()
        }
    }
}