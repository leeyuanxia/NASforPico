package com.homenas.pico.spatial

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Rect
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import android.view.Surface
import com.homenas.pico.data.CinemaEnvironment
import com.homenas.pico.data.VrProjectionMode
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshIndexSizeType
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.MeshVertexAttribute
import com.pico.spatial.core.ecs.resource.MeshVertexAttributeType
import com.pico.spatial.core.ecs.resource.RawMesh
import com.pico.spatial.core.ecs.resource.RawMeshDescriptorBuilder
import com.pico.spatial.core.ecs.resource.RawMeshStreamAttribute
import com.pico.spatial.core.ecs.resource.RawMeshStreamLayout
import com.pico.spatial.core.ecs.resource.SurfaceRenderTexture
import com.pico.spatial.core.ecs.resource.VideoMaterial
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val SKY_TAG = "NasCinemaSky"

/**
 * Owns a single static skybox [SurfaceRenderTexture] + [VideoMaterial] slot rendered via
 * Android's native `BufferQueue` → `SPR-RenderTextureBufferQueue_V` path (identical to our
 * crystal-clear 4K video/photo player — completely bypasses `TextureResource.load`'s `vkutils`
 * `DMABUFHEAPS` `avc: denied` uploader that produced full-screen prismatic rainbow glare on
 * PICO OS 6.3.0!).
 */
class SkySurfaceSlot(
    val width: Int,
    val height: Int,
    val surfaceRenderTexture: SurfaceRenderTexture,
    val surface: Surface,
    val videoMaterial: VideoMaterial,
    val tag: String,
) {
    private val closed = AtomicBoolean(false)
    private val eglLock = Any()
    private var retainedDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var retainedConfig: EGLConfig? = null
    private var retainedEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    val isValid: Boolean
        get() = !closed.get() && surfaceRenderTexture.valid && videoMaterial.valid

    /**
     * Runs [block] while holding [eglLock], reusing an already-connected producer [EGLSurface]
     * across dynamic foveated patch updates (NEVER calling `eglDestroySurface` between frames,
     * since PICO OS 6.3's `SPR-RenderTextureBufferQueue_V` immediately invokes `freeBuffer` on
     * `BufferQueueProducer::disconnect`!).
     */
    internal inline fun <R> runWithEglLock(
        block: (display: EGLDisplay, config: EGLConfig?, eglSurface: EGLSurface) -> R,
    ): R = synchronized(eglLock) {
        block(retainedDisplay, retainedConfig, retainedEglSurface)
    }

    /**
     * Retains the producer [EGLSurface] connection (already unbound from any thread/context) for
     * the lifetime of this skybox slot until [close] retires it.
     */
    internal fun retainEglSurface(display: EGLDisplay, config: EGLConfig, eglSurface: EGLSurface): Boolean {
        synchronized(eglLock) {
            if (closed.get()) return false
            if (retainedEglSurface === eglSurface && retainedDisplay === display) {
                retainedConfig = config
                return true
            }
            if (retainedEglSurface != EGL14.EGL_NO_SURFACE && retainedDisplay != EGL14.EGL_NO_DISPLAY) {
                runCatching { EGL14.eglDestroySurface(retainedDisplay, retainedEglSurface) }
                runCatching { EGL14.eglTerminate(retainedDisplay) }
            }
            retainedDisplay = display
            retainedConfig = config
            retainedEglSurface = eglSurface
            return true
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val disp: EGLDisplay
        val eglSurf: EGLSurface
        synchronized(eglLock) {
            disp = retainedDisplay
            eglSurf = retainedEglSurface
            retainedDisplay = EGL14.EGL_NO_DISPLAY
            retainedConfig = null
            retainedEglSurface = EGL14.EGL_NO_SURFACE
        }
        if (eglSurf != EGL14.EGL_NO_SURFACE && disp != EGL14.EGL_NO_DISPLAY) {
            runCatching { EGL14.eglDestroySurface(disp, eglSurf) }
            runCatching { EGL14.eglTerminate(disp) }
        }
        runCatching { surface.release() }
        runCatching { surfaceRenderTexture.close() }
        runCatching { videoMaterial.close() }
    }
}

/** Pre-decoded bitmap slice ready to blit onto a reused foveated [SkySurfaceSlot]. */
class DecodedPatchSlices(
    val items: List<Pair<Bitmap, SkyPatchSlice>>,
    val sourceW: Int,
    val sourceH: Int,
    val sample: Int,
) {
    fun recycle() {
        items.forEach { (bmp, _) -> runCatching { if (!bmp.isRecycled) bmp.recycle() } }
    }
}

/**
 * Holds the three static world-fixed dome geometries (`r = 18 m`, `96×48` subdivision):
 * - [fullDome]: complete 360°×180° sphere for single-texture `8K` (`8192×4096`) and `4K` scenes.
 * - [outerDomeWithCutout] + [front16kPatch]: exact non-overlapping split sharing bit-identical
 *   border 3D vertices (`c ∈ [24..72]` = `180°` yaw, `r ∈ [6..36]` = `+67.5°..-45°` elevation)
 *   for true native `16K` (`45.5 px/deg`) zero-seam, zero-z-fighting rendering!
 */
class CinemaDomeMeshes(radiusMeters: Float = CinemaSkyboxHelper.DEFAULT_DOME_RADIUS_M) {
    val fullDome: MeshResource = CinemaSkyboxHelper.createEquirectangularDomeMesh(
        radiusMeters = radiusMeters,
        cutoutFrontPatch = false,
    )
    val outerDomeWithCutout: MeshResource = CinemaSkyboxHelper.createEquirectangularDomeMesh(
        radiusMeters = radiusMeters,
        cutoutFrontPatch = true,
    )
    val front16kPatch: MeshResource = CinemaSkyboxHelper.createFront16kPatchMesh(
        radiusMeters = radiusMeters,
    )

    fun close() {
        runCatching { fullDome.close() }
        runCatching { outerDomeWithCutout.close() }
        runCatching { front16kPatch.close() }
    }
}

/**
 * Stereoscopic-ready VR video/photo dome meshes (`r = 8.0 m`) rendered via `VideoMaterial`
 * (`SIDE_BY_SIDE` or `MONO`). Supports seamless instant switching between `VR 180°` and `VR 360°`.
 */
class VrDomeMeshes(radiusMeters: Float = 8.0f) {
    val dome360: MeshResource = CinemaSkyboxHelper.createEquirectangularDomeMesh(
        radiusMeters = radiusMeters,
        cutoutFrontPatch = false,
    )
    val dome180: MeshResource = CinemaSkyboxHelper.createVr180HemisphereMesh(
        radiusMeters = radiusMeters,
    )

    fun meshFor(mode: VrProjectionMode): MeshResource? = when (mode) {
        VrProjectionMode.VR_360 -> dome360
        VrProjectionMode.VR_180 -> dome180
        VrProjectionMode.FLAT -> null
    }

    fun close() {
        runCatching { dome360.close() }
        runCatching { dome180.close() }
    }
}

/**
 * Helper for crisp, right-side-up, world-fixed, zero-glare 360°×180° equirectangular skybox
 * spheres in `NasCinema3DStage`.
 *
 * UV convention verified against both `DepthMeshController(flipV = true)` and `VideoMaterial`:
 * - `UV0.v = 1.0` at zenith top (`+Y`), `UV0.v = 0.0` at nadir bottom (`-Y`).
 * - `UV0.u = 0.5` straight ahead (`-Z`, behind cinema screen), `0.25` left (`-X`), `0.75` right (`+X`).
 *
 * Upload pipeline:
 * - Decodes baseline sRGB JPEGs with ARM64 NEON `libjpeg-turbo` (`BitmapRegionDecoder` in 4
 *   overlapped horizontal strips → only ~40 MB peak Java heap even for `8192×5120` 16K front!).
 * - Blits each strip onto the [SurfaceRenderTexture] via a one-shot `EGL14` (`GLES20`) context
 *   using the exact hardware UBWC `RGBA8888` producer path proven glitch-free by
 *   [StereoSurfacePipeline], then tears down the EGL context immediately (zero idle threads!).
 * - Falls back automatically to `Surface.lockCanvas(null)` (`SkCanvas`) if EGL fails.
 */
object CinemaSkyboxHelper {
    const val DEFAULT_DOME_RADIUS_M = 18.0f
    const val FOVEATED_PATCH_RADIUS_M = 17.88f
    const val EYE_TRACKING_PERMISSION = "com.picovr.permission.EYE_TRACKING"

    private const val OFF_POS = 0
    private const val OFF_NRM = 12
    private const val OFF_UV = 24
    private const val STRIDE = 32

    private const val LON_SEGS = FoveatedSkyMath.LON_SEGS
    private const val LAT_SEGS = FoveatedSkyMath.LAT_SEGS

    // Exact integer alignment with 16384x8192 master:
    // cols 24..72 -> u=0.25..0.75 -> x=4096..12288 (width 8192)
    // rows 6..36  -> vTop=0.125..0.750 -> y=1024..6144 (height 5120)
    private const val PATCH_C0 = FoveatedSkyMath.FRONT_C0
    private const val PATCH_C1 = FoveatedSkyMath.FRONT_C1
    private const val PATCH_R0 = FoveatedSkyMath.FRONT_R0
    private const val PATCH_R1 = FoveatedSkyMath.FRONT_R1

    private const val STRIP_COUNT = 4
    private const val STRIP_PAD_PX = 4

    val BASE_4K_LADDER: List<Pair<Int, Int>> = listOf(
        4096 to 2048,
        2048 to 1024,
    )

    val UPGRADE_8K_LADDER: List<Pair<Int, Int>> = listOf(
        8192 to 4096,
        6144 to 3072,
    )

    val FRONT_16K_LADDER: List<Pair<Int, Int>> = listOf(
        8192 to 5120,
        6144 to 3840,
        4096 to 2560,
    )

    /**
     * Gaze/head-tracked `67.5° × 45°` (`18×12` cells) dynamic foveated patch ladder:
     * `3072×2048` carries **EXACT 1:1 native 16K angular density (`45.5 px/deg`)** using only
     * `24 MB` (1 buffer initial) / `48 MB` (2 buffers streaming), saving `208–232 MB` VRAM vs
     * static `8K outer (128 MB) + 16K front (160 MB) = 288 MB`!
     */
    val FOVEATED_PATCH_LADDER: List<Pair<Int, Int>> = listOf(
        3072 to 2048,
        2304 to 1536,
        1536 to 1024,
    )

    fun createEquirectangularDomeMesh(
        radiusMeters: Float = DEFAULT_DOME_RADIUS_M,
        cutoutFrontPatch: Boolean = false,
    ): MeshResource {
        val gw = LON_SEGS + 1
        val gh = LAT_SEGS + 1
        val vertexCount = gw * gh
        val patchQuads = if (cutoutFrontPatch) (PATCH_C1 - PATCH_C0) * (PATCH_R1 - PATCH_R0) else 0
        val indexCount = (LON_SEGS * LAT_SEGS - patchQuads) * 6

        return RawMeshDescriptorBuilder().use { b ->
            val desc = b
                .streamLayout(RawMeshStreamLayout(bufferSlot = 0, baseOffset = 0, stride = STRIDE))
                .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.POSITION, MeshVertexAttributeType.FLOAT3, false, OFF_POS, 0))
                .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.NORMAL, MeshVertexAttributeType.FLOAT3, false, OFF_NRM, 0))
                .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.UV0, MeshVertexAttributeType.FLOAT2, false, OFF_UV, 0))
                .vertexCount(vertexCount)
                .indexCount(indexCount)
                .indexType(MeshIndexSizeType.UNSIGNED_SHORT)
                .isDynamic(false)
                .boundingBox(BoundingBox(Vector3.ZERO, Vector3(radiusMeters, radiusMeters, radiusMeters)))
                .addSubMesh(0, indexCount, 0, if (cutoutFrontPatch) "sky_outer" else "sky_full")
                .build()

            desc.use { d ->
                RawMesh.create(d).use { raw ->
                    raw.populateIndicesBuffer { buf ->
                        var pos = 0
                        for (r in 0 until LAT_SEGS) {
                            val rowStart = r * gw
                            val nextRow = rowStart + gw
                            for (c in 0 until LON_SEGS) {
                                if (cutoutFrontPatch && r in PATCH_R0 until PATCH_R1 && c in PATCH_C0 until PATCH_C1) {
                                    continue
                                }
                                val tl = rowStart + c
                                val tr = tl + 1
                                val bl = nextRow + c
                                val br = bl + 1
                                buf.putShort(pos, tl.toShort()); pos += 2
                                buf.putShort(pos, bl.toShort()); pos += 2
                                buf.putShort(pos, tr.toShort()); pos += 2

                                buf.putShort(pos, tr.toShort()); pos += 2
                                buf.putShort(pos, bl.toShort()); pos += 2
                                buf.putShort(pos, br.toShort()); pos += 2
                            }
                        }
                        true
                    }
                    raw.populateVertexBuffer(bufferSlot = 0) { buf ->
                        var off = 0
                        val twoPi = PI * 2.0
                        for (r in 0 until gh) {
                            val vTopDown = r.toDouble() / LAT_SEGS.toDouble()
                            val phi = vTopDown * PI
                            val sinPhi = sin(phi)
                            val cosPhi = cos(phi)
                            // Matches DepthMeshController(flipV = true) + VideoMaterial: v = 1.0 at zenith (+Y), 0.0 at nadir (-Y)
                            val vUv = (1.0 - vTopDown).toFloat().coerceIn(0.0005f, 0.9995f)
                            for (c in 0 until gw) {
                                val u = c.toDouble() / LON_SEGS.toDouble()
                                val theta = (u - 0.5) * twoPi
                                val nx = (sinPhi * sin(theta)).toFloat()
                                val ny = cosPhi.toFloat()
                                val nz = (-sinPhi * cos(theta)).toFloat()

                                buf.putFloat(off + OFF_POS, nx * radiusMeters)
                                buf.putFloat(off + OFF_POS + 4, ny * radiusMeters)
                                buf.putFloat(off + OFF_POS + 8, nz * radiusMeters)
                                buf.putFloat(off + OFF_NRM, -nx)
                                buf.putFloat(off + OFF_NRM + 4, -ny)
                                buf.putFloat(off + OFF_NRM + 8, -nz)
                                buf.putFloat(off + OFF_UV, u.toFloat())
                                buf.putFloat(off + OFF_UV + 4, vUv)
                                off += STRIDE
                            }
                        }
                        true
                    }
                    val meshName = if (cutoutFrontPatch) "NasCinemaSkyOuterMesh" else "NasCinemaSkyFullMesh"
                    MeshResource.createWithRawMesh(raw, meshName).apply { toGlobal() }
                }
            }
        }
    }

    /** Exact matching `180° × 112.5°` spherical patch sharing bit-identical border vertices with [outerDomeWithCutout]. */
    fun createFront16kPatchMesh(radiusMeters: Float = DEFAULT_DOME_RADIUS_M): MeshResource =
        createSphericalPatchMesh(
            c0 = PATCH_C0,
            cols = PATCH_C1 - PATCH_C0,
            r0 = PATCH_R0,
            rows = PATCH_R1 - PATCH_R0,
            radiusMeters = radiusMeters,
            meshName = "NasCinemaSkyFront16kMesh",
        )

    /**
     * Full `180° × 180°` equirectangular VR180 hemisphere centered straight ahead (`-Z`),
     * spanning `theta ∈ [-90°, +90°]` horizontally and `phi ∈ [0°, 180°]` vertically.
     */
    fun createVr180HemisphereMesh(
        radiusMeters: Float = 8.0f,
        lonSegs: Int = 64,
        latSegs: Int = 48,
    ): MeshResource {
        val gw = lonSegs + 1
        val gh = latSegs + 1
        val vertexCount = gw * gh
        val indexCount = lonSegs * latSegs * 6

        return RawMeshDescriptorBuilder().use { b ->
            val desc = b
                .streamLayout(RawMeshStreamLayout(bufferSlot = 0, baseOffset = 0, stride = STRIDE))
                .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.POSITION, MeshVertexAttributeType.FLOAT3, false, OFF_POS, 0))
                .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.NORMAL, MeshVertexAttributeType.FLOAT3, false, OFF_NRM, 0))
                .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.UV0, MeshVertexAttributeType.FLOAT2, false, OFF_UV, 0))
                .vertexCount(vertexCount)
                .indexCount(indexCount)
                .indexType(MeshIndexSizeType.UNSIGNED_SHORT)
                .isDynamic(false)
                .boundingBox(BoundingBox(Vector3.ZERO, Vector3(radiusMeters, radiusMeters, radiusMeters)))
                .addSubMesh(0, indexCount, 0, "vr180_dome")
                .build()

            desc.use { d ->
                RawMesh.create(d).use { raw ->
                    raw.populateIndicesBuffer { buf ->
                        var pos = 0
                        for (r in 0 until latSegs) {
                            val rowStart = r * gw
                            val nextRow = rowStart + gw
                            for (c in 0 until lonSegs) {
                                val tl = rowStart + c
                                val tr = tl + 1
                                val bl = nextRow + c
                                val br = bl + 1
                                buf.putShort(pos, tl.toShort()); pos += 2
                                buf.putShort(pos, bl.toShort()); pos += 2
                                buf.putShort(pos, tr.toShort()); pos += 2

                                buf.putShort(pos, tr.toShort()); pos += 2
                                buf.putShort(pos, bl.toShort()); pos += 2
                                buf.putShort(pos, br.toShort()); pos += 2
                            }
                        }
                        true
                    }
                    raw.populateVertexBuffer(bufferSlot = 0) { buf ->
                        var off = 0
                        for (r in 0 until gh) {
                            val vTopDown = r.toDouble() / latSegs.toDouble()
                            val phi = vTopDown * PI
                            val sinPhi = sin(phi)
                            val cosPhi = cos(phi)
                            val vUv = (1.0 - vTopDown).toFloat().coerceIn(0.0005f, 0.9995f)
                            for (c in 0 until gw) {
                                val u = c.toDouble() / lonSegs.toDouble()
                                // theta in [-pi/2, +pi/2]: u=0 left (-X), u=0.5 straight ahead (-Z), u=1 right (+X)
                                val theta = (u - 0.5) * PI
                                val nx = (sinPhi * sin(theta)).toFloat()
                                val ny = cosPhi.toFloat()
                                val nz = (-sinPhi * cos(theta)).toFloat()

                                buf.putFloat(off + OFF_POS, nx * radiusMeters)
                                buf.putFloat(off + OFF_POS + 4, ny * radiusMeters)
                                buf.putFloat(off + OFF_POS + 8, nz * radiusMeters)
                                buf.putFloat(off + OFF_NRM, -nx)
                                buf.putFloat(off + OFF_NRM + 4, -ny)
                                buf.putFloat(off + OFF_NRM + 8, -nz)
                                buf.putFloat(off + OFF_UV, u.toFloat())
                                buf.putFloat(off + OFF_UV + 4, vUv)
                                off += STRIDE
                            }
                        }
                        true
                    }
                    MeshResource.createWithRawMesh(raw, "NasVr180HemisphereMesh").apply { toGlobal() }
                }
            }
        }
    }

    /**
     * Builds a lightweight world-fixed spherical patch mesh (`247` vertices for `18×12` cells)
     * strictly aligned to the stationary `96×48` dome grid (supports seamless `u = 0/1` wrap
     * when `c0 + cols > 96`). Sits at `r = 17.88 m` inside the unbroken `r = 18.0 m` 4K dome.
     */
    fun createFoveatedPatchMesh(
        spec: SkyPatchSpec,
        radiusMeters: Float = FOVEATED_PATCH_RADIUS_M,
    ): MeshResource = createSphericalPatchMesh(
        c0 = spec.c0,
        cols = spec.cols,
        r0 = spec.r0,
        rows = spec.rows,
        radiusMeters = radiusMeters,
        meshName = "NasCinemaSkyFov_${spec.c0}_${spec.r0}",
    )

    private fun createSphericalPatchMesh(
        c0: Int,
        cols: Int,
        r0: Int,
        rows: Int,
        radiusMeters: Float,
        meshName: String,
    ): MeshResource {
        val gw = cols + 1
        val gh = rows + 1
        val vertexCount = gw * gh
        val indexCount = cols * rows * 6

        return RawMeshDescriptorBuilder().use { b ->
            val desc = b
                .streamLayout(RawMeshStreamLayout(bufferSlot = 0, baseOffset = 0, stride = STRIDE))
                .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.POSITION, MeshVertexAttributeType.FLOAT3, false, OFF_POS, 0))
                .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.NORMAL, MeshVertexAttributeType.FLOAT3, false, OFF_NRM, 0))
                .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.UV0, MeshVertexAttributeType.FLOAT2, false, OFF_UV, 0))
                .vertexCount(vertexCount)
                .indexCount(indexCount)
                .indexType(MeshIndexSizeType.UNSIGNED_SHORT)
                .isDynamic(false)
                .boundingBox(BoundingBox(Vector3.ZERO, Vector3(radiusMeters, radiusMeters, radiusMeters)))
                .addSubMesh(0, indexCount, 0, "sky_patch")
                .build()

            desc.use { d ->
                RawMesh.create(d).use { raw ->
                    raw.populateIndicesBuffer { buf ->
                        var pos = 0
                        for (pr in 0 until rows) {
                            val rowStart = pr * gw
                            val nextRow = rowStart + gw
                            for (pc in 0 until cols) {
                                val tl = rowStart + pc
                                val tr = tl + 1
                                val bl = nextRow + pc
                                val br = bl + 1
                                buf.putShort(pos, tl.toShort()); pos += 2
                                buf.putShort(pos, bl.toShort()); pos += 2
                                buf.putShort(pos, tr.toShort()); pos += 2

                                buf.putShort(pos, tr.toShort()); pos += 2
                                buf.putShort(pos, bl.toShort()); pos += 2
                                buf.putShort(pos, br.toShort()); pos += 2
                            }
                        }
                        true
                    }
                    raw.populateVertexBuffer(bufferSlot = 0) { buf ->
                        var off = 0
                        val twoPi = PI * 2.0
                        for (pr in 0 until gh) {
                            val r = r0 + pr
                            val vTopDown = r.toDouble() / LAT_SEGS.toDouble()
                            val phi = vTopDown * PI
                            val sinPhi = sin(phi)
                            val cosPhi = cos(phi)
                            // v = 1.0 at top edge (row r0), v = 0.0 at bottom edge (row r0 + rows)
                            val patchV = (1.0 - pr.toDouble() / rows.toDouble()).toFloat()
                            for (pc in 0 until gw) {
                                val c = c0 + pc
                                val u = c.toDouble() / LON_SEGS.toDouble()
                                val theta = (u - 0.5) * twoPi
                                val nx = (sinPhi * sin(theta)).toFloat()
                                val ny = cosPhi.toFloat()
                                val nz = (-sinPhi * cos(theta)).toFloat()
                                val patchU = (pc.toDouble() / cols.toDouble()).toFloat()

                                buf.putFloat(off + OFF_POS, nx * radiusMeters)
                                buf.putFloat(off + OFF_POS + 4, ny * radiusMeters)
                                buf.putFloat(off + OFF_POS + 8, nz * radiusMeters)
                                buf.putFloat(off + OFF_NRM, -nx)
                                buf.putFloat(off + OFF_NRM + 4, -ny)
                                buf.putFloat(off + OFF_NRM + 8, -nz)
                                buf.putFloat(off + OFF_UV, patchU)
                                buf.putFloat(off + OFF_UV + 4, patchV)
                                off += STRIDE
                            }
                        }
                        true
                    }
                    MeshResource.createWithRawMesh(raw, meshName).apply { toGlobal() }
                }
            }
        }
    }

    /** External app-private directory for ultra-high-res 8K/16K JPEG packs (no storage permission needed). */
    fun externalEnvDir(context: Context): File? = runCatching {
        context.getExternalFilesDir("envs")?.apply { if (!exists()) mkdirs() }
    }.getOrNull()

    fun findExternal16kFullFile(context: Context, env: CinemaEnvironment): File? {
        val key = env.storageKey ?: return null
        val dir = externalEnvDir(context) ?: return null
        return File(dir, "cinema_${key}_16k.jpg").takeIf { it.isFile && it.length() > 2_000_000L }
    }

    fun findExternal16kFrontFile(context: Context, env: CinemaEnvironment): File? {
        val key = env.storageKey ?: return null
        val dir = externalEnvDir(context) ?: return null
        return File(dir, "cinema_${key}_16k_front.jpg").takeIf { it.isFile && it.length() > 1_000_000L }
    }

    fun findExternal8kFile(context: Context, env: CinemaEnvironment): File? {
        val key = env.storageKey ?: return null
        val dir = externalEnvDir(context) ?: return null
        return File(dir, "cinema_${key}_8k.jpg").takeIf { it.isFile && it.length() > 800_000L }
    }

    /** Returns the highest resolution tier currently installed on device for [env] (`16K` / `8K` / `4K`). */
    fun detectInstalledTier(context: Context, env: CinemaEnvironment): String {
        if (findExternal16kFullFile(context, env) != null) return "16K"
        if (findExternal16kFrontFile(context, env) != null) return "16K"
        if (findExternal8kFile(context, env) != null) return "8K"
        return if (env.assetPath != null) "4K" else ""
    }

    /** Honest badge for a dynamic `67.5° × 45°` foveated patch (`3072×2048` = native `16K`). */
    fun formatFoveatedTier(spec: SkyPatchSpec, slotWidth: Int, trackingMode: String): String {
        val res = when (spec.source) {
            SkyPatchSource.FULL_16K, SkyPatchSource.FRONT_16K -> when {
                slotWidth >= 2880 -> "16K"
                slotWidth >= 2160 -> "12K"
                else -> "8K"
            }
            SkyPatchSource.FULL_8K -> "8K"
        }
        return if (trackingMode.isNotBlank()) "$res·$trackingMode" else res
    }

    /** Honest angular-resolution badge based on the actual allocated [SurfaceRenderTexture] width. */
    fun formatFullDomeTier(width: Int): String = when {
        width >= 7680 -> "8K"
        width >= 5760 -> "6K"
        width >= 3840 -> "4K"
        else -> "2K"
    }

    /** Front `180° × 112.5°` patch carries 2× linear angular density compared to a full 360° sphere. */
    fun formatFrontPatchTier(width: Int): String = when {
        width >= 7680 -> "16K"
        width >= 5760 -> "12K"
        width >= 3840 -> "8K"
        else -> "4K"
    }

    /**
     * Creates a bound [SkySurfaceSlot] (`SurfaceRenderTexture` + `Surface` + `VideoMaterial`)
     * on the ECS Main thread. Uses `maxBufferCount = 2` (only 1 `GraphicBuffer` is actually
     * allocated lazily on the single frame post!) with fallback to `3`.
     */
    fun createSurfaceSlot(width: Int, height: Int, tag: String): SkySurfaceSlot? {
        for (bufCount in intArrayOf(2, 3)) {
            var srt: SurfaceRenderTexture? = null
            var surf: Surface? = null
            var mat: VideoMaterial? = null
            try {
                srt = SurfaceRenderTexture(width = width, height = height, maxBufferCount = bufCount).apply {
                    toGlobal()
                }
                if (!srt.valid) {
                    runCatching { srt.close() }
                    continue
                }
                surf = srt.acquireSurface()
                if (surf == null || !surf.isValid) {
                    runCatching { surf?.release() }
                    runCatching { srt.close() }
                    continue
                }
                mat = VideoMaterial(
                    BlendingMode.OPAQUE,
                    VideoDimensionMode.MONO,
                    MaterialCullingMode.NONE,
                    Color4.BLACK,
                ).apply {
                    toGlobal()
                    bindSurfaceRenderTexture(srt)
                }
                if (!mat.valid) {
                    runCatching { mat.close() }
                    runCatching { surf.release() }
                    runCatching { srt.close() }
                    continue
                }
                return SkySurfaceSlot(
                    width = width,
                    height = height,
                    surfaceRenderTexture = srt,
                    surface = surf,
                    videoMaterial = mat,
                    tag = tag,
                )
            } catch (t: Throwable) {
                Log.w(SKY_TAG, "createSurfaceSlot($tag ${width}x${height} buf=$bufCount) failed: ${t.message}")
                runCatching { mat?.close() }
                runCatching { surf?.release() }
                runCatching { srt?.close() }
            }
        }
        return null
    }

    /**
     * Decodes a bundled asset JPEG (`assets/envs/cinema_*.jpg`) and uploads it into [slot]
     * (call on `Dispatchers.IO`!). Returns `true` only once the frame is cleanly posted.
     */
    fun uploadAssetToSlot(
        context: Context,
        assetPath: String,
        slot: SkySurfaceSlot,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        if (!slot.isValid || isCancelled()) return false
        val t0 = System.nanoTime()
        var bmp: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.assets.open(assetPath).use { BitmapFactory.decodeStream(it, null, bounds) }
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) {
                Log.w(SKY_TAG, "Asset bounds invalid: $assetPath (${srcW}x${srcH})")
                return false
            }
            var sample = computeSampleSize(srcW, srcH, slot.width, slot.height)
            bmp = try {
                decodeAssetBitmap(context, assetPath, sample)
            } catch (_: OutOfMemoryError) {
                sample *= 2
                Log.w(SKY_TAG, "OOM decoding asset $assetPath; retrying inSampleSize=$sample")
                decodeAssetBitmap(context, assetPath, sample)
            }
            if (bmp == null || isCancelled() || !slot.isValid) return false

            val ok = uploadSingleBitmapEglOrCanvas(slot, bmp, isCancelled)
            if (ok) {
                val ms = (System.nanoTime() - t0) / 1_000_000L
                Log.i(SKY_TAG, "Uploaded asset [${slot.tag}] ${bmp.width}x${bmp.height} -> ${slot.width}x${slot.height} in ${ms}ms")
            }
            ok
        } catch (t: Throwable) {
            Log.w(SKY_TAG, "uploadAssetToSlot($assetPath -> ${slot.width}x${slot.height}) failed: ${t.message}")
            false
        } finally {
            runCatching { bmp?.takeIf { !it.isRecycled }?.recycle() }
        }
    }

    /**
     * Stream-decodes an external 8K (`8192×4096`) or 16K front (`8192×5120`) baseline JPEG via
     * [BitmapRegionDecoder] in 4 overlapped horizontal strips (~40 MB peak Java heap!) and uploads
     * directly into [slot] via one-shot `EGL14` hardware UBWC rendering (call on `Dispatchers.IO`!).
     */
    fun uploadFileToSlot(
        file: File,
        slot: SkySurfaceSlot,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        if (!slot.isValid || !file.isFile || isCancelled()) return false
        val t0 = System.nanoTime()

        // First probe exact JPEG dimensions cheaply
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) {
            Log.w(SKY_TAG, "File bounds invalid: ${file.name} (${srcW}x${srcH})")
            return false
        }
        val sample = computeSampleSize(srcW, srcH, slot.width, slot.height)

        // Preferred path: 4-strip BitmapRegionDecoder -> EGL14 GLES20 UBWC surface (~40 MB peak heap!)
        val regionDecoder = runCatching {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(file.absolutePath, false)
        }.onFailure {
            Log.w(SKY_TAG, "BitmapRegionDecoder unavailable for ${file.name}: ${it.message}")
        }.getOrNull()

        if (regionDecoder != null) {
            try {
                val eglOk = uploadRegionsViaEgl(regionDecoder, srcW, srcH, sample, slot, isCancelled)
                if (eglOk) {
                    val ms = (System.nanoTime() - t0) / 1_000_000L
                    Log.i(SKY_TAG, "Uploaded file [EGL-4strip ${slot.tag}] ${srcW}x${srcH} (s=$sample) -> ${slot.width}x${slot.height} in ${ms}ms (${file.name})")
                    return true
                }
                if (isCancelled() || !slot.isValid) return false
                val canvasOk = uploadRegionsViaCanvas(regionDecoder, srcW, srcH, sample, slot, isCancelled)
                if (canvasOk) {
                    val ms = (System.nanoTime() - t0) / 1_000_000L
                    Log.i(SKY_TAG, "Uploaded file [Canvas-4strip ${slot.tag}] ${srcW}x${srcH} (s=$sample) -> ${slot.width}x${slot.height} in ${ms}ms (${file.name})")
                    return true
                }
                return false
            } finally {
                runCatching { regionDecoder.recycle() }
            }
        }

        // Fallback path if file is not supported by BitmapRegionDecoder (e.g. progressive JPEG)
        if (isCancelled() || !slot.isValid) return false
        var fullBmp: Bitmap? = null
        return try {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inScaled = false
                inSampleSize = sample
            }
            fullBmp = try {
                BitmapFactory.decodeFile(file.absolutePath, opts)
            } catch (_: OutOfMemoryError) {
                opts.inSampleSize = sample * 2
                Log.w(SKY_TAG, "OOM full-decoding ${file.name}; retrying inSampleSize=${opts.inSampleSize}")
                BitmapFactory.decodeFile(file.absolutePath, opts)
            }
            if (fullBmp == null || isCancelled() || !slot.isValid) return false
            val ok = uploadSingleBitmapEglOrCanvas(slot, fullBmp, isCancelled)
            if (ok) {
                val ms = (System.nanoTime() - t0) / 1_000_000L
                Log.i(SKY_TAG, "Uploaded file [full ${slot.tag}] ${fullBmp.width}x${fullBmp.height} -> ${slot.width}x${slot.height} in ${ms}ms (${file.name})")
            }
            ok
        } catch (t: Throwable) {
            Log.w(SKY_TAG, "Fallback full upload failed for ${file.name}: ${t.message}")
            false
        } finally {
            runCatching { fullBmp?.takeIf { !it.isRecycled }?.recycle() }
        }
    }

    private fun decodeAssetBitmap(context: Context, assetPath: String, sample: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            inSampleSize = sample
        }
        return context.assets.open(assetPath).use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun computeSampleSize(srcW: Int, srcH: Int, dstW: Int, dstH: Int): Int {
        var sample = 1
        while (srcW / (sample * 2) >= dstW && srcH / (sample * 2) >= dstH) {
            sample *= 2
        }
        return sample
    }

    private fun uploadSingleBitmapEglOrCanvas(
        slot: SkySurfaceSlot,
        bitmap: Bitmap,
        isCancelled: () -> Boolean,
    ): Boolean {
        val eglOk = withEglSession(slot) { maxTex, prog, posLoc, uvLoc, texLoc, texId ->
            if (bitmap.width > maxTex || bitmap.height > maxTex || slot.width > maxTex || slot.height > maxTex) {
                Log.w(SKY_TAG, "Bitmap ${bitmap.width}x${bitmap.height} / slot ${slot.width}x${slot.height} exceeds GL_MAX_TEXTURE_SIZE=$maxTex")
                return@withEglSession false
            }
            if (isCancelled() || !slot.isValid) return@withEglSession false
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            val err = GLES20.glGetError()
            if (err != GLES20.GL_NO_ERROR) {
                Log.w(SKY_TAG, "glTexImage2D error=0x${err.toString(16)} for ${slot.tag}")
                return@withEglSession false
            }
            drawStripQuad(prog, posLoc, uvLoc, texLoc, ndcTop = 1f, ndcBot = -1f, tTop = 0f, tBot = 1f)
            true
        }
        if (eglOk) return true
        if (isCancelled() || !slot.isValid) return false

        // Fallback: CPU Skia Canvas draw
        return runCatching {
            val canvas = slot.surface.lockCanvas(null)
            try {
                val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
                canvas.drawColor(AndroidColor.BLACK)
                canvas.drawBitmap(bitmap, null, Rect(0, 0, canvas.width, canvas.height), paint)
            } finally {
                slot.surface.unlockCanvasAndPost(canvas)
            }
            true
        }.onFailure {
            Log.w(SKY_TAG, "Canvas fallback failed for ${slot.tag}: ${it.message}")
        }.getOrDefault(false)
    }

    private fun uploadRegionsViaEgl(
        decoder: BitmapRegionDecoder,
        srcW: Int,
        srcH: Int,
        sample: Int,
        slot: SkySurfaceSlot,
        isCancelled: () -> Boolean,
    ): Boolean = withEglSession(slot) { maxTex, prog, posLoc, uvLoc, texLoc, texId ->
        val expectedStripW = (srcW + sample - 1) / sample
        if (expectedStripW > maxTex || slot.width > maxTex || slot.height > maxTex) {
            Log.w(SKY_TAG, "Slot ${slot.width}x${slot.height} or stripW=$expectedStripW exceeds GL_MAX_TEXTURE_SIZE=$maxTex")
            return@withEglSession false
        }

        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            inSampleSize = sample
        }
        val pad = STRIP_PAD_PX * sample
        for (i in 0 until STRIP_COUNT) {
            if (isCancelled() || !slot.isValid) return@withEglSession false
            val y0 = (i * srcH) / STRIP_COUNT
            val y1 = ((i + 1) * srcH) / STRIP_COUNT
            val decY0 = max(0, y0 - pad)
            val decY1 = min(srcH, y1 + pad)
            val stripBmp = try {
                decoder.decodeRegion(Rect(0, decY0, srcW, decY1), opts)
            } catch (oom: OutOfMemoryError) {
                Log.w(SKY_TAG, "OOM decoding strip $i of ${slot.tag} (${srcW}x${decY1 - decY0} s=$sample)")
                return@withEglSession false
            } ?: return@withEglSession false

            try {
                if (isCancelled() || !slot.isValid) return@withEglSession false
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, stripBmp, 0)
                val err = GLES20.glGetError()
                if (err != GLES20.GL_NO_ERROR) {
                    Log.w(SKY_TAG, "glTexImage2D strip $i error=0x${err.toString(16)} (${stripBmp.width}x${stripBmp.height})")
                    return@withEglSession false
                }
                val ndcTop = 1f - 2f * (y0.toFloat() / srcH.toFloat())
                val ndcBot = 1f - 2f * (y1.toFloat() / srcH.toFloat())
                val decSpan = (decY1 - decY0).toFloat().coerceAtLeast(1f)
                val tTop = (y0 - decY0).toFloat() / decSpan
                val tBot = (y1 - decY0).toFloat() / decSpan
                drawStripQuad(prog, posLoc, uvLoc, texLoc, ndcTop, ndcBot, tTop, tBot)
            } finally {
                if (!stripBmp.isRecycled) stripBmp.recycle()
            }
        }
        true
    }

    private fun uploadRegionsViaCanvas(
        decoder: BitmapRegionDecoder,
        srcW: Int,
        srcH: Int,
        sample: Int,
        slot: SkySurfaceSlot,
        isCancelled: () -> Boolean,
    ): Boolean = runCatching {
        val canvas = slot.surface.lockCanvas(null)
        var completed = false
        try {
            val cw = canvas.width
            val ch = canvas.height
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inScaled = false
                inSampleSize = sample
            }
            canvas.drawColor(AndroidColor.BLACK)
            val pad = STRIP_PAD_PX * sample
            for (i in 0 until STRIP_COUNT) {
                if (isCancelled() || !slot.isValid) return false
                val y0 = (i * srcH) / STRIP_COUNT
                val y1 = ((i + 1) * srcH) / STRIP_COUNT
                val decY0 = max(0, y0 - pad)
                val decY1 = min(srcH, y1 + pad)
                val stripBmp = decoder.decodeRegion(Rect(0, decY0, srcW, decY1), opts) ?: return false
                try {
                    val dstY0 = (y0.toLong() * ch / srcH).toInt()
                    val dstY1 = (y1.toLong() * ch / srcH).toInt()
                    val decSpan = (decY1 - decY0).toFloat().coerceAtLeast(1f)
                    val srcTop = ((y0 - decY0) * stripBmp.height / decSpan).toInt().coerceIn(0, stripBmp.height)
                    val srcBot = ((y1 - decY0) * stripBmp.height / decSpan).toInt().coerceIn(srcTop, stripBmp.height)
                    canvas.drawBitmap(
                        stripBmp,
                        Rect(0, srcTop, stripBmp.width, srcBot),
                        Rect(0, dstY0, cw, dstY1),
                        paint,
                    )
                } finally {
                    if (!stripBmp.isRecycled) stripBmp.recycle()
                }
            }
            completed = true
        } finally {
            slot.surface.unlockCanvasAndPost(canvas)
        }
        completed
    }.onFailure {
        Log.w(SKY_TAG, "uploadRegionsViaCanvas(${slot.tag}) failed: ${it.message}")
    }.getOrDefault(false)

    /**
     * Decodes only the foveated [spec] region (`3072×2048` at 16K or `1536×1024` at 8K) via
     * `BitmapRegionDecoder` (~24 MB transient heap, ~35–60 ms on ARM64 NEON) on `Dispatchers.IO`,
     * while the previous patch stays undisturbed on screen!
     */
    fun decodeFoveatedPatchSlices(
        file: File,
        spec: SkyPatchSpec,
        dstW: Int,
        dstH: Int,
        isCancelled: () -> Boolean = { false },
    ): DecodedPatchSlices? {
        if (!file.isFile || isCancelled()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        val slices = spec.computeSrcSlices(srcW, srcH)
        if (slices.isEmpty()) return null
        val totalCropW = slices.sumOf { it.rightPx - it.leftPx }.coerceAtLeast(1)
        val cropH = (slices[0].bottomPx - slices[0].topPx).coerceAtLeast(1)
        val sample = computeSampleSize(totalCropW, cropH, dstW, dstH)

        val decoder = runCatching {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(file.absolutePath, false)
        }.onFailure {
            Log.w(SKY_TAG, "Foveated BitmapRegionDecoder open failed for ${file.name}: ${it.message}")
        }.getOrNull() ?: return null

        val out = ArrayList<Pair<Bitmap, SkyPatchSlice>>(slices.size)
        return try {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inScaled = false
                inSampleSize = sample
            }
            for (sl in slices) {
                if (isCancelled()) {
                    out.forEach { (b, _) -> runCatching { if (!b.isRecycled) b.recycle() } }
                    return null
                }
                val bmp = try {
                    decoder.decodeRegion(Rect(sl.leftPx, sl.topPx, sl.rightPx, sl.bottomPx), opts)
                } catch (_: OutOfMemoryError) {
                    opts.inSampleSize = sample * 2
                    decoder.decodeRegion(Rect(sl.leftPx, sl.topPx, sl.rightPx, sl.bottomPx), opts)
                }
                if (bmp == null) {
                    out.forEach { (b, _) -> runCatching { if (!b.isRecycled) b.recycle() } }
                    return null
                }
                out.add(bmp to sl)
            }
            DecodedPatchSlices(out, srcW, srcH, opts.inSampleSize)
        } catch (t: Throwable) {
            Log.w(SKY_TAG, "decodeFoveatedPatchSlices(${file.name} $spec) failed: ${t.message}")
            out.forEach { (b, _) -> runCatching { if (!b.isRecycled) b.recycle() } }
            null
        } finally {
            runCatching { decoder.recycle() }
        }
    }

    /**
     * Blits pre-decoded [decoded] region slices onto [slot] reusing its retained `EGLSurface`
     * (~8–15 ms GPU upload, ZERO BufferQueue disconnect!). Caller owns [decoded.recycle].
     */
    fun blitFoveatedPatchSlicesToSlot(
        slot: SkySurfaceSlot,
        decoded: DecodedPatchSlices,
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        if (!slot.isValid || isCancelled() || decoded.items.isEmpty()) return false
        return withEglSession(slot) { maxTex, prog, posLoc, uvLoc, texLoc, texId ->
            if (slot.width > maxTex || slot.height > maxTex) return@withEglSession false
            for ((bmp, sl) in decoded.items) {
                if (isCancelled() || !slot.isValid || bmp.isRecycled) return@withEglSession false
                if (bmp.width > maxTex || bmp.height > maxTex) return@withEglSession false
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
                val err = GLES20.glGetError()
                if (err != GLES20.GL_NO_ERROR) {
                    Log.w(SKY_TAG, "glTexImage2D foveated slice err=0x${err.toString(16)} (${bmp.width}x${bmp.height})")
                    return@withEglSession false
                }
                val sPad = (0.5f / bmp.width.coerceAtLeast(1)).coerceAtMost(0.01f)
                val tPad = (0.5f / bmp.height.coerceAtLeast(1)).coerceAtMost(0.01f)
                drawRectQuad(
                    prog = prog,
                    posLoc = posLoc,
                    uvLoc = uvLoc,
                    texLoc = texLoc,
                    ndcLeft = sl.ndcLeft,
                    ndcRight = sl.ndcRight,
                    ndcTop = 1f,
                    ndcBot = -1f,
                    sLeft = sPad,
                    sRight = 1f - sPad,
                    tTop = tPad,
                    tBot = 1f - tPad,
                )
            }
            true
        }
    }

    /**
     * Runs a self-contained `EGL14` (`GLES20`) blit directly onto [slot.surface] using the exact
     * `RGBA8888` `EGL_WINDOW_BIT` config proven glitch-free on `StereoSurfacePipeline`.
     * Automatically **reuses** [slot]'s retained `(EGLDisplay, EGLConfig, EGLSurface)` on subsequent
     * dynamic foveated patch updates so `BufferQueueProducer::disconnect` never triggers `freeBuffer`!
     */
    private inline fun withEglSession(
        slot: SkySurfaceSlot,
        block: (maxTex: Int, prog: Int, posLoc: Int, uvLoc: Int, texLoc: Int, texId: Int) -> Boolean,
    ): Boolean = slot.runWithEglLock { existingDisp, existingCfg, existingSurf ->
        if (!slot.isValid) return@runWithEglLock false
        val reusing = existingDisp != EGL14.EGL_NO_DISPLAY &&
            existingCfg != null &&
            existingSurf != EGL14.EGL_NO_SURFACE
        var display: EGLDisplay = if (reusing) existingDisp else EGL14.EGL_NO_DISPLAY
        var initialized = false
        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var eglSurface: EGLSurface = if (reusing) existingSurf else EGL14.EGL_NO_SURFACE
        var prog = 0
        var texId = 0
        var surfaceRetainedBySlot = reusing
        try {
            val cfg: EGLConfig = if (reusing) {
                existingCfg!!
            } else {
                display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                if (display == EGL14.EGL_NO_DISPLAY) return@runWithEglLock false
                val ver = IntArray(2)
                if (!EGL14.eglInitialize(display, ver, 0, ver, 1)) return@runWithEglLock false
                initialized = true

                val cfgAttribs = intArrayOf(
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_NONE,
                )
                val configs = arrayOfNulls<EGLConfig>(1)
                val numCfg = IntArray(1)
                if (!EGL14.eglChooseConfig(display, cfgAttribs, 0, configs, 0, 1, numCfg, 0) ||
                    numCfg[0] <= 0 || configs[0] == null
                ) {
                    return@runWithEglLock false
                }
                configs[0]!!
            }

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, cfg, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (context == EGL14.EGL_NO_CONTEXT) return@runWithEglLock false

            if (!reusing) {
                eglSurface = EGL14.eglCreateWindowSurface(display, cfg, slot.surface, intArrayOf(EGL14.EGL_NONE), 0)
                if (eglSurface == EGL14.EGL_NO_SURFACE) {
                    Log.w(SKY_TAG, "eglCreateWindowSurface failed err=0x${EGL14.eglGetError().toString(16)} (${slot.width}x${slot.height})")
                    return@runWithEglLock false
                }
            }
            if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) {
                Log.w(SKY_TAG, "eglMakeCurrent(reuse=$reusing) failed err=0x${EGL14.eglGetError().toString(16)} (${slot.width}x${slot.height})")
                return@runWithEglLock false
            }

            val surfW = IntArray(1)
            val surfH = IntArray(1)
            EGL14.eglQuerySurface(display, eglSurface, EGL14.EGL_WIDTH, surfW, 0)
            EGL14.eglQuerySurface(display, eglSurface, EGL14.EGL_HEIGHT, surfH, 0)
            val vpW = if (surfW[0] > 0) surfW[0] else slot.width
            val vpH = if (surfH[0] > 0) surfH[0] else slot.height

            val maxTexArr = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTexArr, 0)
            val maxTex = maxTexArr[0].coerceAtLeast(2048)

            val maxVpArr = IntArray(2)
            GLES20.glGetIntegerv(GLES20.GL_MAX_VIEWPORT_DIMS, maxVpArr, 0)
            if (maxVpArr[0] in 1 until vpW || maxVpArr[1] in 1 until vpH) {
                Log.w(SKY_TAG, "Viewport ${vpW}x${vpH} exceeds GL_MAX_VIEWPORT_DIMS=${maxVpArr[0]}x${maxVpArr[1]}")
                return@runWithEglLock false
            }

            prog = linkBlitProgram()
            if (prog == 0) return@runWithEglLock false
            val posLoc = GLES20.glGetAttribLocation(prog, "aPos")
            val uvLoc = GLES20.glGetAttribLocation(prog, "aUv")
            val texLoc = GLES20.glGetUniformLocation(prog, "uTex")

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            texId = ids[0]
            if (texId == 0) return@runWithEglLock false
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glViewport(0, 0, vpW, vpH)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(prog)

            val drawn = block(maxTex, prog, posLoc, uvLoc, texLoc, texId)
            if (!drawn) return@runWithEglLock false

            GLES20.glFinish()
            val swapped = EGL14.eglSwapBuffers(display, eglSurface)
            if (!swapped) {
                Log.w(SKY_TAG, "eglSwapBuffers(reuse=$reusing) failed err=0x${EGL14.eglGetError().toString(16)} (${slot.width}x${slot.height})")
                return@runWithEglLock false
            }
            if (texId != 0) {
                runCatching { GLES20.glDeleteTextures(1, intArrayOf(texId), 0) }
                texId = 0
            }
            if (prog != 0) {
                runCatching { GLES20.glDeleteProgram(prog) }
                prog = 0
            }
            runCatching {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            runCatching { EGL14.eglDestroyContext(display, context) }
            context = EGL14.EGL_NO_CONTEXT

            if (!reusing) {
                surfaceRetainedBySlot = slot.retainEglSurface(display, cfg, eglSurface)
            }
            return@runWithEglLock surfaceRetainedBySlot
        } catch (t: Throwable) {
            Log.w(SKY_TAG, "withEglSession(${slot.tag} ${slot.width}x${slot.height} reuse=$reusing) error: ${t.message}")
            return@runWithEglLock false
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY && context != EGL14.EGL_NO_CONTEXT) {
                if (texId != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(texId), 0) }
                if (prog != 0) runCatching { GLES20.glDeleteProgram(prog) }
                runCatching {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                }
            }
            if (context != EGL14.EGL_NO_CONTEXT) {
                runCatching { EGL14.eglDestroyContext(display, context) }
            }
            if (!surfaceRetainedBySlot && !reusing) {
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    runCatching { EGL14.eglDestroySurface(display, eglSurface) }
                }
                if (initialized && display != EGL14.EGL_NO_DISPLAY) {
                    runCatching { EGL14.eglTerminate(display) }
                }
            }
            runCatching { EGL14.eglReleaseThread() }
        }
    }

    private fun drawStripQuad(
        prog: Int,
        posLoc: Int,
        uvLoc: Int,
        texLoc: Int,
        ndcTop: Float,
        ndcBot: Float,
        tTop: Float,
        tBot: Float,
    ) = drawRectQuad(
        prog = prog,
        posLoc = posLoc,
        uvLoc = uvLoc,
        texLoc = texLoc,
        ndcLeft = -1f,
        ndcRight = 1f,
        ndcTop = ndcTop,
        ndcBot = ndcBot,
        sLeft = 0f,
        sRight = 1f,
        tTop = tTop,
        tBot = tBot,
    )

    private fun drawRectQuad(
        prog: Int,
        posLoc: Int,
        uvLoc: Int,
        texLoc: Int,
        ndcLeft: Float,
        ndcRight: Float,
        ndcTop: Float,
        ndcBot: Float,
        sLeft: Float,
        sRight: Float,
        tTop: Float,
        tBot: Float,
    ) {
        val verts = floatArrayOf(
            ndcLeft, ndcBot, sLeft, tBot,
            ndcRight, ndcBot, sRight, tBot,
            ndcLeft, ndcTop, sLeft, tTop,
            ndcRight, ndcTop, sRight, tTop,
        )
        val buf = ByteBuffer.allocateDirect(verts.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(verts)
        GLES20.glUseProgram(prog)
        GLES20.glUniform1i(texLoc, 0)
        buf.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, buf)
        buf.position(2)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(uvLoc)
    }

    private fun linkBlitProgram(): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, BLIT_VS)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, BLIT_FS)
        if (vs == 0 || fs == 0) {
            if (vs != 0) GLES20.glDeleteShader(vs)
            if (fs != 0) GLES20.glDeleteShader(fs)
            return 0
        }
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.w(SKY_TAG, "Sky blit link failed: ${GLES20.glGetProgramInfoLog(prog)}")
            GLES20.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        if (s == 0) return 0
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            Log.w(SKY_TAG, "Sky blit shader compile failed: ${GLES20.glGetShaderInfoLog(s)}")
            GLES20.glDeleteShader(s)
            return 0
        }
        return s
    }

    private const val BLIT_VS = """
        attribute vec2 aPos;
        attribute vec2 aUv;
        varying vec2 vUv;
        void main() {
            gl_Position = vec4(aPos, 0.0, 1.0);
            vUv = aUv;
        }
    """

    private const val BLIT_FS = """
        precision highp float;
        uniform sampler2D uTex;
        varying vec2 vUv;
        void main() {
            vec3 rgb = texture2D(uTex, vUv).rgb;
            gl_FragColor = vec4(rgb, 1.0);
        }
    """

    /** Loads a lightweight downsampled UI preview thumbnail from assets (safe on IO dispatcher). */
    fun decodePreviewThumbnail(context: Context, assetPath: String, maxWidth: Int = 320): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.assets.open(assetPath).use { BitmapFactory.decodeStream(it, null, bounds) }
            val w = bounds.outWidth.coerceAtLeast(1)
            var sample = 1
            while (w / (sample * 2) >= maxWidth) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            context.assets.open(assetPath).use { BitmapFactory.decodeStream(it, null, opts) }
        }.getOrNull()
    }
}
