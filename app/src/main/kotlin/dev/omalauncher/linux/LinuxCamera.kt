package dev.omalauncher.linux

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import androidx.annotation.Keep
import androidx.annotation.WorkerThread
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import kotlin.math.abs

object LinuxCamera {
    private const val TAG = "camera"
    private const val UNKNOWN = -1
    private const val TURN_AFTER = 60
    private val OFFERED = listOf(Size(640, 480), Size(1280, 720), Size(1920, 1080))

    class Lens(
        val device: String,
        val id: String,
        val name: String,
        val facing: Int,
        val sensor: Int,
        val sizes: List<Size>,
    )

    @Volatile var lenses: List<Lens> = emptyList()
        private set

    var ask: ((Boolean) -> Unit) -> Unit = { it(false) }

    private lateinit var context: Context
    private var runtimeDir: File? = null
    private val thread by lazy { HandlerThread("linux-camera").apply { start() } }
    private val worker by lazy { Handler(thread.looper) }
    private val main = Handler(Looper.getMainLooper())
    private val open = HashMap<Int, Shot>()

    @Volatile private var upright = UNKNOWN
    private val tilt by lazy {
        object : OrientationEventListener(context) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                val nearest = (degrees + 45) / 90 % 4 * 90
                if (upright == UNKNOWN || abs((degrees - upright + 540) % 360 - 180) > TURN_AFTER) upright = nearest
            }
        }
    }

    private class Shot(
        val device: CameraDevice,
        val reader: ImageReader,
        var session: CameraCaptureSession? = null,
    )

    fun bindings(runtimeDir: File): Map<String, File> = lenses.map { it.device }.mapNotNull { name -> File(runtimeDir, name).takeIf { it.exists() }?.let { "/dev/$name" to it } }.toMap()

    @JvmStatic private external fun listen(
        path: String,
        minor: Int,
        name: String,
        sizes: IntArray,
    ): Boolean

    @JvmStatic private external fun picture(
        camera: Int,
        y: ByteBuffer,
        u: ByteBuffer,
        v: ByteBuffer,
        width: Int,
        height: Int,
        yRow: Int,
        uvRow: Int,
        uvStep: Int,
        rotation: Int,
    )

    @WorkerThread
    @Synchronized
    fun start(
        context: Context,
        runtimeDir: File,
    ) {
        if (lenses.isNotEmpty()) return
        this.context = context.applicationContext
        this.runtimeDir = runtimeDir
        val found = runCatching { find() }.onFailure { Log.w(TAG, "no cameras", it) }.getOrDefault(emptyList())
        if (found.isEmpty()) return
        val loaded = runCatching { System.loadLibrary("cameradevice") }.onFailure { Log.w(TAG, "no camera library", it) }.isSuccess
        if (!loaded) return
        lenses =
            found.filterIndexed { i, lens ->
                val sizes = lens.sizes.flatMap { listOf(it.width, it.height) }.toIntArray()
                listen(File(runtimeDir, lens.device).path, i, lens.name, sizes)
            }
    }

    private fun find(): List<Lens> {
        val manager = context.getSystemService(CameraManager::class.java)
        val ids = manager.cameraIdList.map { it to manager.getCameraCharacteristics(it) }
        return listOf(CameraCharacteristics.LENS_FACING_FRONT to "Front camera", CameraCharacteristics.LENS_FACING_BACK to "Back camera").mapNotNull { (facing, name) ->
            val (id, info) = ids.firstOrNull { it.second.get(CameraCharacteristics.LENS_FACING) == facing } ?: return@mapNotNull null
            val yuv = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            val longest = yuv.maxOfOrNull { maxOf(it.width, it.height) } ?: 0
            val sizes = OFFERED.filter { it.width <= longest }
            if (sizes.isEmpty()) null else Lens("", id, name, facing, info.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0, sizes)
        }.mapIndexed { i, lens -> Lens("video$i", lens.id, lens.name, lens.facing, lens.sensor, lens.sizes) }
    }

    private fun allowed() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    @Keep
    @JvmStatic
    fun started(
        camera: Int,
        width: Int,
        height: Int,
        fps: Int,
    ) {
        if (allowed()) {
            worker.post { begin(camera, width, height, fps) }
            return
        }
        main.post { ask { granted -> if (granted) worker.post { begin(camera, width, height, fps) } } }
    }

    @Keep
    @JvmStatic
    fun stopped(camera: Int) {
        worker.post { end(camera) }
    }

    private fun rotation(lens: Lens): Int {
        val turned = upright.coerceAtLeast(0)
        return if (lens.facing == CameraCharacteristics.LENS_FACING_FRONT) (lens.sensor - turned + 360) % 360 else (lens.sensor + turned) % 360
    }

    private fun source(
        lens: Lens,
        width: Int,
        height: Int,
        sideways: Boolean,
    ): Size {
        val info = context.getSystemService(CameraManager::class.java).getCameraCharacteristics(lens.id)
        val sizes = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty().sortedBy { it.width * it.height }
        fun covers(s: Size) = if (sideways) s.height >= width && s.width * width >= s.height * height else s.width >= width && s.height >= height
        return sizes.firstOrNull(::covers) ?: sizes.last()
    }

    @SuppressLint("MissingPermission")
    private fun begin(
        camera: Int,
        width: Int,
        height: Int,
        fps: Int,
    ) {
        end(camera)
        val lens = lenses.getOrNull(camera) ?: return
        if (!allowed()) return
        if (open.isEmpty()) tilt.enable()
        val turn = rotation(lens)
        val size = source(lens, width, height, turn % 180 != 0)
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
        reader.setOnImageAvailableListener({ r ->
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            image.use {
                val p = it.planes
                if (p.size == 3) picture(camera, p[0].buffer, p[1].buffer, p[2].buffer, it.width, it.height, p[0].rowStride, p[1].rowStride, p[1].pixelStride, rotation(lens))
            }
        }, worker)
        val manager = context.getSystemService(CameraManager::class.java)
        runCatching {
            manager.openCamera(
                lens.id,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        val shot = Shot(device, reader)
                        open[camera] = shot
                        capture(shot, lens, fps)
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        if (open[camera]?.device === device) end(camera) else device.close()
                    }

                    override fun onError(
                        device: CameraDevice,
                        error: Int,
                    ) {
                        Log.w(TAG, "${lens.name}: error $error")
                        if (open[camera]?.device === device) end(camera) else device.close()
                    }
                },
                worker,
            )
        }.onFailure {
            Log.w(TAG, "can't open ${lens.name}", it)
            reader.close()
            if (open.isEmpty()) tilt.disable()
        }
        Log.i(TAG, "${lens.name}: ${size.width}x${size.height} for ${width}x$height at $fps fps, turned $turn")
    }

    private fun capture(
        shot: Shot,
        lens: Lens,
        fps: Int,
    ) {
        val info = context.getSystemService(CameraManager::class.java).getCameraCharacteristics(lens.id)
        val ranges = info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        val range = ranges.filter { fps in it }.minByOrNull { it.upper - it.lower } ?: ranges.maxByOrNull { it.upper } ?: Range(fps, fps)
        val here = Executor { worker.post(it) }
        val callback =
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    shot.session = session
                    val request =
                        shot.device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                            addTarget(shot.reader.surface)
                            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
                        }
                    runCatching { session.setRepeatingRequest(request.build(), null, worker) }.onFailure { Log.w(TAG, "capture", it) }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    Log.w(TAG, "${lens.name}: session refused")
                }
            }
        runCatching {
            shot.device.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(shot.reader.surface)), here, callback))
        }.onFailure { Log.w(TAG, "session", it) }
    }

    private fun end(camera: Int) {
        val shot = open.remove(camera) ?: return
        runCatching { shot.session?.close() }
        runCatching { shot.device.close() }
        shot.reader.close()
        if (open.isEmpty()) tilt.disable()
    }
}
