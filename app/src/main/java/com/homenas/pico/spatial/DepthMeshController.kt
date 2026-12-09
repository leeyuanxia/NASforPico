package com.homenas.pico.spatial

import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.SceneUpdateContext
import com.pico.spatial.core.ecs.System
import com.pico.spatial.core.ecs.resource.MeshIndexSizeType
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.MeshVertexAttribute
import com.pico.spatial.core.ecs.resource.MeshVertexAttributeType
import com.pico.spatial.core.ecs.resource.RawMesh
import com.pico.spatial.core.ecs.resource.RawMeshDescriptorBuilder
import com.pico.spatial.core.ecs.resource.RawMeshStreamAttribute
import com.pico.spatial.core.ecs.resource.RawMeshStreamLayout
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.dsl.registerSystem
import com.pico.spatial.ui.foundation.dsl.unregisterSystem
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Dynamic subdivided 3D relief & curved-cinema mesh backed by PICO Spatial SDK [RawMesh].
 *
 * Updates run strictly on the main thread inside [DepthMeshUpdateSystem] (ECS-first design).
 * Both image (`UnlitMaterial` + `TextureResource`) and live video (`VideoMaterial` +
 * `SurfaceRenderTexture`) share this controller so every 2D photo/video smoothly inflates
 * into true stereoscopic 6DoF 3D relief with optional cylindrical cinema curvature.
 */
class DepthMeshController(
    val cols: Int = DEFAULT_COLS,
    val rows: Int = DEFAULT_ROWS,
    private val flipV: Boolean = false,
    initialWidthMeters: Float = 1.6f,
    initialHeightMeters: Float = 0.9f,
    maxHalfExtentMeters: Float = 2.6f,
) : Closeable {

    val gridWidth: Int = cols + 1
    val gridHeight: Int = rows + 1
    val vertexCount: Int = gridWidth * gridHeight
    val indexCount: Int = cols * rows * 6

    val meshResource: MeshResource

    @Volatile private var closed: Boolean = false
    private val depthLock = Any()

    private val currentDepth = FloatArray(vertexCount) { 0.5f }
    private val targetDepth = FloatArray(vertexCount) { 0.5f }
    private var depthDirty = false

    private var currentWidth = initialWidthMeters
    private var targetWidth = initialWidthMeters
    private var currentHeight = initialHeightMeters
    private var targetHeight = initialHeightMeters

    private var currentStrength = 0f
    private var targetStrength = 0f

    private var currentCurvature = 0f
    private var targetCurvature = 0f

    private var geometryDirty = true

    // Cached normalized horizontal/vertical coordinates to keep per-frame math tight.
    private val uCoords = FloatArray(gridWidth) { it.toFloat() / cols.toFloat() }
    private val nxCoords = FloatArray(gridWidth) { (it.toFloat() / cols.toFloat()) * 2f - 1f }
    private val vCoords = FloatArray(gridHeight) { r ->
        val raw = r.toFloat() / rows.toFloat()
        if (flipV) 1f - raw else raw
    }
    private val nyCoords = FloatArray(gridHeight) { r ->
        1f - (r.toFloat() / rows.toFloat()) * 2f // +1 at top row, -1 at bottom row
    }

    init {
        meshResource = buildMesh(maxHalfExtentMeters)
        meshResource.toGlobal()
        DepthMeshSystemHost.attach(this)
    }

    /** Thread-safe update of the target depth grid (0 = far, 1 = near, row 0 = top). */
    fun setTargetDepth(grid: FloatArray, immediate: Boolean = false) {
        if (closed || grid.size != vertexCount) return
        synchronized(depthLock) {
            grid.copyInto(targetDepth, 0, 0, vertexCount)
            if (immediate) {
                grid.copyInto(currentDepth, 0, 0, vertexCount)
            }
            depthDirty = true
            geometryDirty = true
        }
    }

    /** Resets depth cleanly to a flat plane (used when switching media items). */
    fun resetFlat(immediate: Boolean = false) {
        if (closed) return
        synchronized(depthLock) {
            targetDepth.fill(0.5f)
            if (immediate) {
                currentDepth.fill(0.5f)
                currentStrength = 0f
            }
            depthDirty = true
            geometryDirty = true
        }
    }

    fun setParameters(
        widthMeters: Float,
        heightMeters: Float,
        strengthMeters: Float,
        curvature: Float,
        immediate: Boolean = false,
    ) {
        if (closed) return
        synchronized(depthLock) {
            val w = widthMeters.coerceIn(0.15f, 4.8f)
            val h = heightMeters.coerceIn(0.10f, 3.6f)
            val s = strengthMeters.coerceIn(0f, 1.2f)
            val c = curvature.coerceIn(0f, 1f)
            val changed = abs(w - targetWidth) > 1e-4f ||
                abs(h - targetHeight) > 1e-4f ||
                abs(s - targetStrength) > 1e-4f ||
                abs(c - targetCurvature) > 1e-4f
            targetWidth = w
            targetHeight = h
            targetStrength = s
            targetCurvature = c
            if (immediate) {
                currentWidth = w
                currentHeight = h
                currentStrength = s
                currentCurvature = c
                geometryDirty = true
            } else if (changed) {
                geometryDirty = true
            }
        }
    }

    /** Called once per frame on the ECS main thread by [DepthMeshUpdateSystem]. */
    internal fun stepOnMainThread(rawDt: Float) {
        if (closed || !meshResource.valid) return
        val dt = rawDt.coerceIn(0.001f, 0.08f)
        val geomAlpha = 1f - exp(-dt * 11f)
        val depthAlpha = 1f - exp(-dt * 7.5f)

        var shouldUpload = false
        synchronized(depthLock) {
            if (!geometryDirty && !depthDirty) return

            var stillMoving = false

            if (abs(targetWidth - currentWidth) > 0.0004f) {
                currentWidth += (targetWidth - currentWidth) * geomAlpha
                stillMoving = true
                shouldUpload = true
            } else if (currentWidth != targetWidth) {
                currentWidth = targetWidth
                shouldUpload = true
            }

            if (abs(targetHeight - currentHeight) > 0.0004f) {
                currentHeight += (targetHeight - currentHeight) * geomAlpha
                stillMoving = true
                shouldUpload = true
            } else if (currentHeight != targetHeight) {
                currentHeight = targetHeight
                shouldUpload = true
            }

            if (abs(targetStrength - currentStrength) > 0.0004f) {
                currentStrength += (targetStrength - currentStrength) * geomAlpha
                stillMoving = true
                shouldUpload = true
            } else if (currentStrength != targetStrength) {
                currentStrength = targetStrength
                shouldUpload = true
            }

            if (abs(targetCurvature - currentCurvature) > 0.0004f) {
                currentCurvature += (targetCurvature - currentCurvature) * geomAlpha
                stillMoving = true
                shouldUpload = true
            } else if (currentCurvature != targetCurvature) {
                currentCurvature = targetCurvature
                shouldUpload = true
            }

            if (depthDirty) {
                var maxDelta = 0f
                for (i in 0 until vertexCount) {
                    val diff = targetDepth[i] - currentDepth[i]
                    val ad = abs(diff)
                    if (ad > maxDelta) maxDelta = ad
                    if (ad > 0.0008f) {
                        currentDepth[i] += diff * depthAlpha
                    } else {
                        currentDepth[i] = targetDepth[i]
                    }
                }
                shouldUpload = true
                depthDirty = maxDelta > 0.0012f
                if (depthDirty) stillMoving = true
            }

            if (geometryDirty) {
                shouldUpload = true
                geometryDirty = stillMoving
            }
        }

        if (shouldUpload) {
            uploadVertices()
        }
    }

    private fun uploadVertices() {
        val w = currentWidth
        val h = currentHeight
        val strength = currentStrength
        val curv = currentCurvature
        meshResource.updateRawMeshVertexBuffer(bufferSlot = 0) { buf ->
            writeVertexBuffer(buf, w, h, strength, curv)
            true
        }
    }

    private fun buildMesh(maxHalfExtent: Float): MeshResource {
        val descBuilder = RawMeshDescriptorBuilder()
        return descBuilder.use { b ->
            val desc = b
                .streamLayout(RawMeshStreamLayout(bufferSlot = 0, baseOffset = 0, stride = STRIDE))
                .streamAttribute(
                    RawMeshStreamAttribute(
                        MeshVertexAttribute.POSITION,
                        MeshVertexAttributeType.FLOAT3,
                        false,
                        OFF_POS,
                        0,
                    )
                )
                .streamAttribute(
                    RawMeshStreamAttribute(
                        MeshVertexAttribute.NORMAL,
                        MeshVertexAttributeType.FLOAT3,
                        false,
                        OFF_NRM,
                        0,
                    )
                )
                .streamAttribute(
                    RawMeshStreamAttribute(
                        MeshVertexAttribute.UV0,
                        MeshVertexAttributeType.FLOAT2,
                        false,
                        OFF_UV,
                        0,
                    )
                )
                .vertexCount(vertexCount)
                .indexCount(indexCount)
                .indexType(MeshIndexSizeType.UNSIGNED_SHORT)
                .isDynamic(true)
                .boundingBox(
                    BoundingBox(
                        center = Vector3.ZERO,
                        halfExtent = Vector3(maxHalfExtent, maxHalfExtent, 1.5f),
                    )
                )
                .addSubMesh(0, indexCount, 0, "depth_screen")
                .build()

            desc.use { d ->
                RawMesh.create(d).use { raw ->
                    raw.populateIndicesBuffer { buf ->
                        var pos = 0
                        for (r in 0 until rows) {
                            val rowStart = r * gridWidth
                            val nextRow = rowStart + gridWidth
                            for (c in 0 until cols) {
                                val tl = rowStart + c
                                val tr = tl + 1
                                val bl = nextRow + c
                                val br = bl + 1
                                // Counter-clockwise winding viewed from +Z (right-handed Y-up)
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
                        writeVertexBuffer(buf, currentWidth, currentHeight, currentStrength, currentCurvature)
                        true
                    }
                    MeshResource.createWithRawMesh(raw, "NasDepthReliefMesh")
                }
            }
        }
    }

    private fun writeVertexBuffer(
        buf: ByteBuffer,
        width: Float,
        height: Float,
        strength: Float,
        curvature: Float,
    ) {
        val hw = width * 0.5f
        val hh = height * 0.5f
        val thetaMax = curvature * MAX_HALF_ARC_RAD
        val useCurve = thetaMax > 0.002f
        val radius = if (useCurve) hw / thetaMax else 0f

        // Precompute column curve terms once per upload (97 cols vs 5917 verts)
        val colX = FloatArray(gridWidth)
        val colZ = FloatArray(gridWidth)
        val colNx = FloatArray(gridWidth)
        val colNz = FloatArray(gridWidth)
        if (useCurve) {
            for (c in 0 until gridWidth) {
                val theta = nxCoords[c] * thetaMax
                val st = sin(theta)
                val ct = cos(theta)
                colX[c] = radius * st
                colZ[c] = radius * (1f - ct)
                colNx[c] = -st
                colNz[c] = ct
            }
        }

        var vIdx = 0
        var byteOff = 0
        if (useCurve) {
            for (r in 0 until gridHeight) {
                val py = nyCoords[r] * hh
                val v = vCoords[r]
                for (c in 0 until gridWidth) {
                    val disp = (currentDepth[vIdx] - 0.5f) * strength
                    val nrmX = colNx[c]
                    val nrmZ = colNz[c]
                    buf.putFloat(byteOff + OFF_POS, colX[c] + nrmX * disp)
                    buf.putFloat(byteOff + OFF_POS + 4, py)
                    buf.putFloat(byteOff + OFF_POS + 8, colZ[c] + nrmZ * disp)
                    buf.putFloat(byteOff + OFF_NRM, nrmX)
                    buf.putFloat(byteOff + OFF_NRM + 4, 0f)
                    buf.putFloat(byteOff + OFF_NRM + 8, nrmZ)
                    buf.putFloat(byteOff + OFF_UV, uCoords[c])
                    buf.putFloat(byteOff + OFF_UV + 4, v)
                    vIdx++
                    byteOff += STRIDE
                }
            }
        } else {
            for (r in 0 until gridHeight) {
                val py = nyCoords[r] * hh
                val v = vCoords[r]
                for (c in 0 until gridWidth) {
                    val pz = (currentDepth[vIdx] - 0.5f) * strength
                    buf.putFloat(byteOff + OFF_POS, nxCoords[c] * hw)
                    buf.putFloat(byteOff + OFF_POS + 4, py)
                    buf.putFloat(byteOff + OFF_POS + 8, pz)
                    buf.putFloat(byteOff + OFF_NRM, 0f)
                    buf.putFloat(byteOff + OFF_NRM + 4, 0f)
                    buf.putFloat(byteOff + OFF_NRM + 8, 1f)
                    buf.putFloat(byteOff + OFF_UV, uCoords[c])
                    buf.putFloat(byteOff + OFF_UV + 4, v)
                    vIdx++
                    byteOff += STRIDE
                }
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        DepthMeshSystemHost.detach(this)
        runCatching {
            if (meshResource.valid) meshResource.close()
        }
    }

    companion object {
        const val DEFAULT_COLS = 96
        const val DEFAULT_ROWS = 60
        private const val STRIDE = 32 // FLOAT3 pos + FLOAT3 nrm + FLOAT2 uv
        private const val OFF_POS = 0
        private const val OFF_NRM = 12
        private const val OFF_UV = 24
        private const val MAX_HALF_ARC_RAD = 0.48f // ~55° total cinema arc
    }
}

/**
 * ECS system registered with the PICO Spatial runtime to drive smooth per-frame vertex
 * buffer interpolation for all active [DepthMeshController] instances.
 */
class DepthMeshUpdateSystem : System() {
    override fun update(context: SceneUpdateContext) {
        DepthMeshSystemHost.stepAll(context.deltaTime)
    }
}

object DepthMeshSystemHost {
    private val controllers = CopyOnWriteArrayList<DepthMeshController>()
    private val systemRefCount = AtomicInteger(0)

    fun attach(controller: DepthMeshController) {
        controllers.addIfAbsent(controller)
    }

    fun detach(controller: DepthMeshController) {
        controllers.remove(controller)
    }

    fun retainSystem() {
        if (systemRefCount.getAndIncrement() == 0) {
            runCatching { registerSystem<DepthMeshUpdateSystem>() }
        }
    }

    fun releaseSystem() {
        val left = systemRefCount.decrementAndGet()
        if (left <= 0) {
            systemRefCount.set(0)
            runCatching { unregisterSystem<DepthMeshUpdateSystem>() }
        }
    }

    internal fun stepAll(dt: Float) {
        for (c in controllers) {
            c.stepOnMainThread(dt)
        }
    }
}
