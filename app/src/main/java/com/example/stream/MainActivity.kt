package com.example.stream

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.stream.databinding.ActivityMainBinding
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    
    private var isStreaming = false
    private var socket: Socket? = null
    private var outputStream: OutputStream? = null
    private val networkExecutor = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(
                this, REQUIRED_PERMISSIONS, REQUEST_CODE_PERMISSIONS
            )
        }

        binding.btnStart.setOnClickListener {
            startStreaming()
        }

        binding.btnStop.setOnClickListener {
            stopStreaming()
        }

        cameraExecutor = Executors.newSingleThreadExecutor()
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val cameraProvider: ProcessCameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder()
                .build()
                .also {
                    it.setSurfaceProvider(binding.viewFinder.surfaceProvider)
                }

            val imageAnalyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor) { imageProxy ->
                        if (isStreaming) {
                            sendFrame(imageProxy)
                        } else {
                            imageProxy.close()
                        }
                    }
                }

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this, cameraSelector, preview, imageAnalyzer
                )
            } catch (exc: Exception) {
                Log.e(TAG, "Use case binding failed", exc)
            }

        }, ContextCompat.getMainExecutor(this))
    }

    private fun startStreaming() {
        // .trim() is CRITICAL to remove hidden spaces
        val ip = binding.etIpAddress.text.toString().trim()
        val portString = binding.etPort.text.toString().trim()

        if (ip.isEmpty() || portString.isEmpty()) {
            Toast.makeText(this, "Please enter IP and Port", Toast.LENGTH_SHORT).show()
            return
        }

        val port = portString.toIntOrNull() ?: 8888
        
        binding.tvStatus.text = "Status: Connecting to $ip..."
        binding.btnStart.isEnabled = false

        networkExecutor.execute {
            try {
                val newSocket = Socket()
                // Connect with a 5-second timeout to avoid long hangs
                newSocket.connect(InetSocketAddress(ip, port), 5000)
                socket = newSocket
                outputStream = newSocket.getOutputStream()
                isStreaming = true
                
                runOnUiThread {
                    binding.tvStatus.text = "Status: Connected to $ip:$port"
                    binding.btnStart.isEnabled = false
                    binding.btnStop.isEnabled = true
                    Toast.makeText(this, "Connected Successfully!", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Connection failed", e)
                val errorMessage = e.localizedMessage ?: e.message ?: "Unknown Error"
                runOnUiThread {
                    binding.tvStatus.text = "Error: $errorMessage"
                    Toast.makeText(this, "Failed: $errorMessage\n1. Check Python is running\n2. Disable Firewall", Toast.LENGTH_LONG).show()
                    binding.btnStart.isEnabled = true
                }
            }
        }
    }

    private fun stopStreaming() {
        isStreaming = false
        networkExecutor.execute {
            try {
                outputStream?.close()
                socket?.close()
            } catch (e: Exception) {
                Log.e(TAG, "Error closing socket", e)
            } finally {
                socket = null
                outputStream = null
            }
            runOnUiThread {
                binding.tvStatus.text = "Status: Disconnected"
                binding.btnStart.isEnabled = true
                binding.btnStop.isEnabled = false
            }
        }
    }

    private fun sendFrame(imageProxy: ImageProxy) {
        try {
            val nv21 = yuv420888ToNv21(imageProxy)
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, imageProxy.width, imageProxy.height, null)
            val out = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, imageProxy.width, imageProxy.height), 70, out)
            val imageBytes = out.toByteArray()

            outputStream?.let {
                val size = imageBytes.size
                // Protocol: [Size (4 bytes)] [JPEG Data]
                it.write(byteArrayOf(
                    (size shr 24).toByte(),
                    (size shr 16).toByte(),
                    (size shr 8).toByte(),
                    size.toByte()
                ))
                it.write(imageBytes)
                it.flush()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error sending frame", e)
            if (isStreaming) {
                runOnUiThread { stopStreaming() }
            }
        } finally {
            imageProxy.close()
        }
    }

    private fun yuv420888ToNv21(image: ImageProxy): ByteArray {
        val pixelCount = image.width * image.height
        val pixelSizeBits = ImageFormat.getBitsPerPixel(ImageFormat.YUV_420_888)
        val outputBuffer = ByteArray(pixelCount * pixelSizeBits / 8)
        val planes = image.planes

        // Y plane
        val yBuffer = planes[0].buffer
        val yRowStride = planes[0].rowStride
        val yPixelStride = planes[0].pixelStride
        for (row in 0 until image.height) {
            for (col in 0 until image.width) {
                outputBuffer[row * image.width + col] = yBuffer.get(row * yRowStride + col * yPixelStride)
            }
        }

        // V and U planes (interleaved for NV21)
        val uBuffer = planes[1].buffer
        val vBuffer = planes[2].buffer
        val uRowStride = planes[1].rowStride
        val vRowStride = planes[2].rowStride
        val uPixelStride = planes[1].pixelStride
        val vPixelStride = planes[2].pixelStride

        var pos = pixelCount
        for (row in 0 until image.height / 2) {
            for (col in 0 until image.width / 2) {
                outputBuffer[pos++] = vBuffer.get(row * vRowStride + col * vPixelStride)
                outputBuffer[pos++] = uBuffer.get(row * uRowStride + col * uPixelStride)
            }
        }
        return outputBuffer
    }

    private fun allPermissionsGranted() = REQUIRED_PERMISSIONS.all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        networkExecutor.shutdown()
        stopStreaming()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            if (allPermissionsGranted()) {
                startCamera()
            } else {
                Toast.makeText(this, "Permissions not granted.", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    companion object {
        private const val TAG = "CameraXStreaming"
        private const val REQUEST_CODE_PERMISSIONS = 10
        private val REQUIRED_PERMISSIONS = arrayOf(Manifest.permission.CAMERA)
    }
}
