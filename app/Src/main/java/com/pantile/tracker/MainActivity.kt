package com.pantilt.tracker

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        viewFinder = findViewById(R.id.viewFinder)
        switchAutoTrack = findViewById(R.id.switchAutoTrack)
        tvStatus = findViewById(R.id.tvStatus)

        val filter = IntentFilter(ACTION_USB_PERMISSION)
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_CODE)
        }

        findViewById<Button>(R.id.btnConnectUsb).setOnClickListener {
            connectToArduino()
        }

        findViewById<Button>(R.id.btnSwitchCam).setOnClickListener {
            isFrontCamera = !isFrontCamera
            startCamera()
        }

        findViewById<Button>(R.id.btnRight).setOnClickListener { sendCommand("R") }
        findViewById<Button>(R.id.btnLeft).setOnClickListener { sendCommand("L") }
        findViewById<Button>(R.id.btnUp).setOnClickListener { sendCommand("U") }
        findViewById<Button>(R.id.btnDown).setOnClickListener { sendCommand("D") }
        findViewById<Button>(R.id.btnCenter).setOnClickListener { sendCommand("C") }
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
            val permissionIntent = PendingIntent.getBroadcast(this, 0, Intent(ACTION_USB_PERMISSION), flags)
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
