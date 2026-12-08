package com.pantilt.tracker

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var viewFinder: PreviewView
    private lateinit var switchAutoTrack: SwitchCompat
    private lateinit var tvStatus: TextView

    private var usbSerialPort: UsbSerialPort? = null
    private var lastCommandTime = 0L
    private val deadZone = 60
    private var isFrontCamera = false

    companion object {
        private const val ACTION_USB_PERMISSION = "com.pantilt.tracker.USB_PERMISSION"
        private const val CAMERA_PERMISSION_CODE = 101
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (ACTION_USB_PERMISSION == intent.action) {
                synchronized(this) {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted) {
                        openSerialPort()
                    } else {
                        tvStatus.text = "الحالة: تم رفض إذن USB"
                    }
                }
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = RelativeLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        viewFinder = PreviewView(this)
        root.addView(
            viewFinder,
            RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#99000000"))
            setPadding(dp(10), dp(16), dp(10), dp(10))
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val btnConnectUsb = Button(this).apply {
            text = "اتصال USB"
            setOnClickListener { connectToArduino() }
        }

        val btnSwitchCam = Button(this).apply {
            text = "تبديل الكاميرا"
            setOnClickListener {
                isFrontCamera = !isFrontCamera
                startCamera()
            }
        }

        switchAutoTrack = SwitchCompat(this).apply {
            text = "تتبع تلقائي "
            setTextColor(Color.WHITE)
            textSize = 15f
        }

        topRow.addView(btnConnectUsb)
        topRow.addView(btnSwitchCam)
        topRow.addView(switchAutoTrack)

        tvStatus = TextView(this).apply {
            text = "الحالة: غير متصل بالأردوينو"
            setTextColor(Color.parseColor("#FFD54F"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }

        topBar.addView(topRow)
        topBar.addView(tvStatus)

        val topParams = RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            addRule(RelativeLayout.ALIGN_PARENT_TOP)
        }
        root.addView(topBar, topParams)

        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#99000000"))
            setPadding(dp(12), dp(12), dp(12), dp(16))
        }

        fun makeDirButton(label: String, cmd: String): Button {
            return Button(this).apply {
                text = label
                layoutParams = LinearLayout.LayoutParams(dp(80), dp(48)).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
                setOnClickListener { sendCommand(cmd) }
            }
        }

        val midRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        midRow.addView(makeDirButton("◀", "L"))
        midRow.addView(makeDirButton("وسط", "C"))
        midRow.addView(makeDirButton("▶", "R"))

        bottomBar.addView(makeDirButton("▲", "U"))
        bottomBar.addView(midRow)
        bottomBar.addView(makeDirButton("▼", "D"))

        val bottomParams = RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            addRule(RelativeLayout.ALIGN_PARENT_BOTTOM)
        }
        root.addView(bottomBar, bottomParams)

        setContentView(root)

        val filter = IntentFilter(ACTION_USB_PERMISSION)
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_CODE)
        }
    }

    private fun connectToArduino() {
        val manager = getSystemService(Context.USB_SERVICE) as UsbManager
        val availableDrivers = UsbSerialProber.getDefaultProber().findAllDrivers(manager)
        if (availableDrivers.isEmpty()) {
            tvStatus.text = "الحالة: لم يتم العثور على أردوينو"
            Toast.makeText(this, "تأكد من توصيل كابل OTG بالأردوينو", Toast.LENGTH_SHORT).show()
            return
        }

        val driver = availableDrivers[0]
        if (!manager.hasPermission(driver.device)) {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val explicitIntent = Intent(ACTION_USB_PERMISSION).apply { setPackage(packageName) }
            val permissionIntent = PendingIntent.getBroadcast(this, 0, explicitIntent, flags)
            manager.requestPermission(driver.device, permissionIntent)
            return
        }

        openSerialPort()
    }

    private fun openSerialPort() {
        val manager = getSystemService(Context.USB_SERVICE) as UsbManager
        val availableDrivers = UsbSerialProber.getDefaultProber().findAllDrivers(manager)
        if (availableDrivers.isEmpty()) return

        val driver = availableDrivers[0]
        val connection = manager.openDevice(driver.device) ?: return

        try {
            usbSerialPort = driver.ports[0]
            usbSerialPort?.open(connection)
            usbSerialPort?.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            tvStatus.text = "الحالة: متصل بالأردوينو وجاهز"
            Toast.makeText(this, "تم الاتصال بنجاح!", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            tvStatus.text = "الحالة: خطأ في فتح المنفذ"
        }
    }

    private fun sendCommand(cmd: String) {
        try {
            usbSerialPort?.write(cmd.toByteArray(), 100)
        } catch (_: Exception) {
        }
    }

    @OptIn(ExperimentalGetImage::class)
    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        val options = ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .build()
        val objectDetector = ObjectDetection.getClient(options)

        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(viewFinder.surfaceProvider)
            }

            val imageAnalyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { analysis ->
                    analysis.setAnalyzer(Executors.newSingleThreadExecutor()) { imageProxy ->
                        val mediaImage = imageProxy.image
                        if (mediaImage != null && switchAutoTrack.isChecked) {
                            val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                            val imgWidth = image.width
                            val imgHeight = image.height

                            objectDetector.process(image)
                                .addOnSuccessListener { objects ->
                                    val now = System.currentTimeMillis()
                                    if (objects.isNotEmpty() && now - lastCommandTime > 80) {
                                        val box = objects[0].boundingBox
                                        val rawDeltaX = box.centerX() - (imgWidth / 2)
                                        val deltaX = if (isFrontCamera) -rawDeltaX else rawDeltaX
                                        val deltaY = box.centerY() - (imgHeight / 2)

                                        if (deltaX > deadZone) sendCommand("R")
                                        else if (deltaX < -deadZone) sendCommand("L")

                                        if (deltaY > deadZone) sendCommand("D")
                                        else if (deltaY < -deadZone) sendCommand("U")

                                        lastCommandTime = now
                                    }
                                }
                                .addOnCompleteListener { imageProxy.close() }
                        } else {
                            imageProxy.close()
                        }
                    }
                }

            val cameraSelector = if (isFrontCamera) {
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }

            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageAnalyzer)

        }, ContextCompat.getMainExecutor(this))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_CODE && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(usbReceiver)
        try {
            usbSerialPort?.close()
        } catch (_: Exception) {
        }
    }
}
