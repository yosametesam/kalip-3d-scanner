package com.kalip3d.scanner.reconstruction

/**
 * Metric bounding box dimensions of a reconstructed 3D object in millimeters.
 */
data class MeshDimensionsMm(
    val widthMm: Float,
    val heightMm: Float,
    val depthMm: Float,
    val minX: Float,
    val minY: Float,
    val minZ: Float,
    val maxX: Float,
    val maxY: Float,
    val maxZ: Float
)

/**
 * Post-processing operations for reconstructed 3D meshes:
 *  - Taubin (lambda / mu) shrinkage-free surface smoothing to remove ToF/stereo noise
 *    while preserving accurate metric dimensions.
 *  - Bounding box metrology computation.
 */
object MeshPostProcessor {

    /**
     * Applies Taubin smoothing (positive lambda pass followed by negative mu inflation pass)
     * so metric volume is preserved while high-frequency sensor ripple is attenuated.
     */
    fun taubinSmooth(
        mesh: ReconstructedMesh,
        iterations: Int,
        lambda: Float = 0.45f,
        mu: Float = -0.47f
    ): ReconstructedMesh {
        if (iterations <= 0 || mesh.vertexCount == 0 || mesh.triangleCount == 0) {
            return mesh
        }

        val vCount = mesh.vertexCount
        val neighbors = Array(vCount) { HashSet<Int>(8) }
        val indices = mesh.indices
        var t = 0
        while (t < indices.size) {
            val a = indices[t]
            val b = indices[t + 1]
            val c = indices[t + 2]
            neighbors[a].add(b); neighbors[a].add(c)
            neighbors[b].add(a); neighbors[b].add(c)
            neighbors[c].add(a); neighbors[c].add(b)
            t += 3
        }

        var current = mesh.positions.copyOf()
        var next = FloatArray(current.size)

        fun laplacianStep(factor: Float) {
            for (v in 0 until vCount) {
                val adj = neighbors[v]
                val vi = v * 3
                if (adj.isEmpty()) {
                    next[vi] = current[vi]
                    next[vi + 1] = current[vi + 1]
                    next[vi + 2] = current[vi + 2]
                    continue
                }
                var sx = 0f; var sy = 0f; var sz = 0f
                for (n in adj) {
                    val ni = n * 3
                    sx += current[ni]
                    sy += current[ni + 1]
                    sz += current[ni + 2]
                }
                val invN = 1f / adj.size.toFloat()
                val avgX = sx * invN
                val avgY = sy * invN
                val avgZ = sz * invN
                next[vi] = current[vi] + factor * (avgX - current[vi])
                next[vi + 1] = current[vi + 1] + factor * (avgY - current[vi + 1])
                next[vi + 2] = current[vi + 2] + factor * (avgZ - current[vi + 2])
            }
            val tmp = current
            current = next
            next = tmp
        }

        repeat(iterations) {
            laplacianStep(lambda)
            laplacianStep(mu)
        }

        val recomputedNormals = MarchingTetrahedraExtractor.computeAreaWeightedNormals(current, indices)
        return ReconstructedMesh(current, recomputedNormals, mesh.colors.copyOf(), indices.copyOf())
    }

    fun measureDimensions(mesh: ReconstructedMesh): MeshDimensionsMm {
        if (mesh.vertexCount == 0) {
            return MeshDimensionsMm(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        }
        var minX = Float.POSITIVE_INFINITY; var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY; var maxZ = Float.NEGATIVE_INFINITY
        val p = mesh.positions
        var i = 0
        while (i < p.size) {
            val x = p[i]; val y = p[i + 1]; val z = p[i + 2]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
            i += 3
        }
        return MeshDimensionsMm(
            widthMm = (maxX - minX) * 1000f,
            heightMm = (maxY - minY) * 1000f,
            depthMm = (maxZ - minZ) * 1000f,
            minX = minX, minY = minY, minZ = minZ,
            maxX = maxX, maxY = maxY, maxZ = maxZ
        )
    }
}
