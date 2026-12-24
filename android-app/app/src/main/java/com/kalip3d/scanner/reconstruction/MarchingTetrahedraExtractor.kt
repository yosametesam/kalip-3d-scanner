package com.kalip3d.scanner.reconstruction

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Extracted indexed 3D triangle mesh with smooth outward vertex normals and RGB vertex colors.
 */
class ReconstructedMesh(
    /** Packed xyz vertex positions in meters (length = vertexCount * 3). */
    val positions: FloatArray,
    /** Packed unit outward vertex normals (length = vertexCount * 3). */
    val normals: FloatArray,
    /** Packed RGB vertex colors in [0f, 1f] (length = vertexCount * 3). */
    val colors: FloatArray,
    /** Triangle indices (length = triangleCount * 3). */
    val indices: IntArray
) {
    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = indices.size / 3
}

/**
 * Watertight zero-crossing isosurface mesh extractor using Kuhn's 6-tetrahedra cube decomposition
 * (Marching Tetrahedra). Every shared cube face uses an identical diagonal across neighbors,
 * eliminating Marching Cubes face-ambiguity cracks while guaranteeing consistent outward winding.
 */
object MarchingTetrahedraExtractor {

    // 8 cube corner local offsets (x, y, z)
    private val CORNER_DX = intArrayOf(0, 1, 1, 0, 0, 1, 1, 0)
    private val CORNER_DY = intArrayOf(0, 0, 1, 1, 0, 0, 1, 1)
    private val CORNER_DZ = intArrayOf(0, 0, 0, 0, 1, 1, 1, 1)

    // 6 Kuhn tetrahedra sharing the main diagonal (0 -> 6) with identical face diagonals across cubes
    private val TETRAHEDRA = arrayOf(
        intArrayOf(0, 1, 2, 6),
        intArrayOf(0, 2, 3, 6),
        intArrayOf(0, 3, 7, 6),
        intArrayOf(0, 7, 4, 6),
        intArrayOf(0, 4, 5, 6),
        intArrayOf(0, 5, 1, 6)
    )

    fun extract(volume: TsdfVolume, minVoxelWeight: Float = 0.25f): ReconstructedMesh {
        val res = volume.res
        val tsdf = volume.tsdf
        val weight = volume.weight
        val cr = volume.colorR
        val cg = volume.colorG
        val cb = volume.colorB
        val voxelSize = volume.voxelSize
        val ox = volume.originX
        val oy = volume.originY
        val oz = volume.originZ

        // Spatial-hash edge-key -> welded vertex index
        val edgeVertexMap = HashMap<Long, Int>(32768)
        val posList = FloatArrayBuilder(32768)
        val colList = FloatArrayBuilder(32768)
        val idxList = IntArrayBuilder(65536)

        val cornerIdx = IntArray(8)
        val cornerVal = FloatArray(8)
        val cornerX = FloatArray(8)
        val cornerY = FloatArray(8)
        val cornerZ = FloatArray(8)
        val cornerR = FloatArray(8)
        val cornerG = FloatArray(8)
        val cornerB = FloatArray(8)

        fun getOrCreateEdgeVertex(aLocal: Int, bLocal: Int): Int {
            val idA = cornerIdx[aLocal]
            val idB = cornerIdx[bLocal]
            val lo = if (idA < idB) idA else idB
            val hi = if (idA < idB) idB else idA
            val key = (lo.toLong() shl 32) or (hi.toLong() and 0xFFFFFFFFL)

            val existing = edgeVertexMap[key]
            if (existing != null) return existing

            val va = cornerVal[aLocal]
            val vb = cornerVal[bLocal]
            val denom = vb - va
            val t = if (abs(denom) > 1e-6f) (-va / denom).coerceIn(0.0f, 1.0f) else 0.5f

            val px = cornerX[aLocal] + t * (cornerX[bLocal] - cornerX[aLocal])
            val py = cornerY[aLocal] + t * (cornerY[bLocal] - cornerY[aLocal])
            val pz = cornerZ[aLocal] + t * (cornerZ[bLocal] - cornerZ[aLocal])

            val r = ((cornerR[aLocal] + t * (cornerR[bLocal] - cornerR[aLocal])) / 255f).coerceIn(0f, 1f)
            val g = ((cornerG[aLocal] + t * (cornerG[bLocal] - cornerG[aLocal])) / 255f).coerceIn(0f, 1f)
            val b = ((cornerB[aLocal] + t * (cornerB[bLocal] - cornerB[aLocal])) / 255f).coerceIn(0f, 1f)

            val newIdx = posList.size / 3
            posList.add3(px, py, pz)
            colList.add3(r, g, b)
            edgeVertexMap[key] = newIdx
            return newIdx
        }

        /**
         * Emits triangle (v0, v1, v2) oriented outward so its geometric normal aligns with the
         * positive TSDF gradient (interior < 0 -> exterior > 0).
         */
        fun emitOrientedTriangle(v0: Int, v1: Int, v2: Int, outDirX: Float, outDirY: Float, outDirZ: Float) {
            if (v0 == v1 || v1 == v2 || v0 == v2) return
            val x0 = posList[v0 * 3]; val y0 = posList[v0 * 3 + 1]; val z0 = posList[v0 * 3 + 2]
            val x1 = posList[v1 * 3]; val y1 = posList[v1 * 3 + 1]; val z1 = posList[v1 * 3 + 2]
            val x2 = posList[v2 * 3]; val y2 = posList[v2 * 3 + 1]; val z2 = posList[v2 * 3 + 2]

            val e1x = x1 - x0; val e1y = y1 - y0; val e1z = z1 - z0
            val e2x = x2 - x0; val e2y = y2 - y0; val e2z = z2 - z0
            val nx = e1y * e2z - e1z * e2y
            val ny = e1z * e2x - e1x * e2z
            val nz = e1x * e2y - e1y * e2x

            val dot = nx * outDirX + ny * outDirY + nz * outDirZ
            if (dot >= 0f) {
                idxList.add3(v0, v1, v2)
            } else {
                idxList.add3(v0, v2, v1)
            }
        }

        val inside = IntArray(4)
        val outside = IntArray(4)

        for (z in 0 until res - 1) {
            for (y in 0 until res - 1) {
                for (x in 0 until res - 1) {
                    var anyValid = true
                    var hasNeg = false
                    var hasPos = false

                    for (c in 0 until 8) {
                        val cx = x + CORNER_DX[c]
                        val cy = y + CORNER_DY[c]
                        val cz = z + CORNER_DZ[c]
                        val idx = volume.index(cx, cy, cz)
                        if (weight[idx] < minVoxelWeight) {
                            anyValid = false
                            break
                        }
                        val v = tsdf[idx]
                        cornerIdx[c] = idx
                        cornerVal[c] = v
                        if (v < 0f) hasNeg = true else hasPos = true
                    }

                    if (!anyValid || !hasNeg || !hasPos) continue

                    // Populate world positions & colors only for active surface cubes
                    for (c in 0 until 8) {
                        val idx = cornerIdx[c]
                        cornerX[c] = ox + (x + CORNER_DX[c] + 0.5f) * voxelSize
                        cornerY[c] = oy + (y + CORNER_DY[c] + 0.5f) * voxelSize
                        cornerZ[c] = oz + (z + CORNER_DZ[c] + 0.5f) * voxelSize
                        cornerR[c] = cr[idx]
                        cornerG[c] = cg[idx]
                        cornerB[c] = cb[idx]
                    }

                    for (tet in TETRAHEDRA) {
                        var inCount = 0
                        var outCount = 0
                        for (k in 0 until 4) {
                            val c = tet[k]
                            if (cornerVal[c] < 0f) {
                                inside[inCount++] = c
                            } else {
                                outside[outCount++] = c
                            }
                        }

                        if (inCount == 0 || outCount == 0) continue

                        // Outward vector points from centroid of inside corners -> centroid of outside corners
                        var inCx = 0f; var inCy = 0f; var inCz = 0f
                        for (k in 0 until inCount) {
                            val c = inside[k]
                            inCx += cornerX[c]; inCy += cornerY[c]; inCz += cornerZ[c]
                        }
                        inCx /= inCount; inCy /= inCount; inCz /= inCount

                        var outCx = 0f; var outCy = 0f; var outCz = 0f
                        for (k in 0 until outCount) {
                            val c = outside[k]
                            outCx += cornerX[c]; outCy += cornerY[c]; outCz += cornerZ[c]
                        }
                        outCx /= outCount; outCy /= outCount; outCz /= outCount

                        val dirX = outCx - inCx
                        val dirY = outCy - inCy
                        val dirZ = outCz - inCz

                        when (inCount) {
                            1 -> {
                                val a = inside[0]
                                val v0 = getOrCreateEdgeVertex(a, outside[0])
                                val v1 = getOrCreateEdgeVertex(a, outside[1])
                                val v2 = getOrCreateEdgeVertex(a, outside[2])
                                emitOrientedTriangle(v0, v1, v2, dirX, dirY, dirZ)
                            }
                            3 -> {
                                val b = outside[0]
                                val v0 = getOrCreateEdgeVertex(inside[0], b)
                                val v1 = getOrCreateEdgeVertex(inside[1], b)
                                val v2 = getOrCreateEdgeVertex(inside[2], b)
                                emitOrientedTriangle(v0, v1, v2, dirX, dirY, dirZ)
                            }
                            2 -> {
                                val i0 = inside[0]; val i1 = inside[1]
                                val o0 = outside[0]; val o1 = outside[1]
                                val v00 = getOrCreateEdgeVertex(i0, o0)
                                val v01 = getOrCreateEdgeVertex(i0, o1)
                                val v10 = getOrCreateEdgeVertex(i1, o0)
                                val v11 = getOrCreateEdgeVertex(i1, o1)
                                // Quad (v00, v01, v11, v10) split consistently along (v00, v11)
                                emitOrientedTriangle(v00, v01, v11, dirX, dirY, dirZ)
                                emitOrientedTriangle(v00, v11, v10, dirX, dirY, dirZ)
                            }
                        }
                    }
                }
            }
        }

        val positions = posList.toFloatArray()
        val colors = colList.toFloatArray()
        val indices = idxList.toIntArray()
        val normals = computeAreaWeightedNormals(positions, indices)
        return ReconstructedMesh(positions, normals, colors, indices)
    }

    fun computeAreaWeightedNormals(positions: FloatArray, indices: IntArray): FloatArray {
        val normals = FloatArray(positions.size)
        var t = 0
        while (t < indices.size) {
            val i0 = indices[t] * 3
            val i1 = indices[t + 1] * 3
            val i2 = indices[t + 2] * 3

            val e1x = positions[i1] - positions[i0]
            val e1y = positions[i1 + 1] - positions[i0 + 1]
            val e1z = positions[i1 + 2] - positions[i0 + 2]

            val e2x = positions[i2] - positions[i0]
            val e2y = positions[i2 + 1] - positions[i0 + 1]
            val e2z = positions[i2 + 2] - positions[i0 + 2]

            val nx = e1y * e2z - e1z * e2y
            val ny = e1z * e2x - e1x * e2z
            val nz = e1x * e2y - e1y * e2x

            normals[i0] += nx; normals[i0 + 1] += ny; normals[i0 + 2] += nz
            normals[i1] += nx; normals[i1 + 1] += ny; normals[i1 + 2] += nz
            normals[i2] += nx; normals[i2 + 1] += ny; normals[i2 + 2] += nz
            t += 3
        }

        var v = 0
        while (v < normals.size) {
            val nx = normals[v]
            val ny = normals[v + 1]
            val nz = normals[v + 2]
            val len = sqrt(nx * nx + ny * ny + nz * nz)
            if (len > 1e-8f) {
                val inv = 1f / len
                normals[v] = nx * inv
                normals[v + 1] = ny * inv
                normals[v + 2] = nz * inv
            } else {
                normals[v] = 0f; normals[v + 1] = 1f; normals[v + 2] = 0f
            }
            v += 3
        }
        return normals
    }

    private class FloatArrayBuilder(initialCap: Int) {
        private var data = FloatArray(initialCap)
        var size: Int = 0
            private set

        fun add3(a: Float, b: Float, c: Float) {
            if (size + 3 > data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = a
            data[size++] = b
            data[size++] = c
        }

        operator fun get(i: Int): Float = data[i]
        fun toFloatArray(): FloatArray = data.copyOf(size)
    }

    private class IntArrayBuilder(initialCap: Int) {
        private var data = IntArray(initialCap)
        var size: Int = 0
            private set

        fun add3(a: Int, b: Int, c: Int) {
            if (size + 3 > data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = a
            data[size++] = b
            data[size++] = c
        }

        fun toIntArray(): IntArray = data.copyOf(size)
    }
}
