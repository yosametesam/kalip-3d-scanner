package com.kalip3d.scanner

import com.kalip3d.scanner.reconstruction.MeshExporters
import com.kalip3d.scanner.reconstruction.ReconstructedMesh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MeshExportersTest {

    private fun sampleTetrahedron(): ReconstructedMesh {
        val pos = floatArrayOf(
            0f, 0.1f, 0f,
            -0.08f, -0.05f, 0.08f,
            0.08f, -0.05f, 0.08f,
            0f, -0.05f, -0.08f
        )
        val norm = floatArrayOf(
            0f, 1f, 0f,
            -0.577f, -0.577f, 0.577f,
            0.577f, -0.577f, 0.577f,
            0f, -0.577f, -0.816f
        )
        val col = floatArrayOf(
            0.9f, 0.55f, 0.28f,
            0.8f, 0.5f, 0.3f,
            0.85f, 0.52f, 0.31f,
            0.75f, 0.48f, 0.29f
        )
        val idx = intArrayOf(
            0, 1, 2,
            0, 2, 3,
            0, 3, 1,
            1, 3, 2
        )
        return ReconstructedMesh(pos, norm, col, idx)
    }

    @Test
    fun exportsValidBinaryGlb20Container() {
        val mesh = sampleTetrahedron()
        val glb = MeshExporters.toGlb(mesh, "TestScan")
        val bb = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN)

        assertEquals(0x46546C67, bb.int) // "glTF"
        assertEquals(2, bb.int)          // glTF version 2
        assertEquals(glb.size, bb.int)   // total length matches

        val jsonChunkLen = bb.int
        assertEquals(0x4E4F534A, bb.int) // "JSON"
        assertEquals(0, jsonChunkLen % 4)

        val jsonBytes = ByteArray(jsonChunkLen)
        bb.get(jsonBytes)
        val jsonStr = String(jsonBytes, Charsets.UTF_8)
        assertTrue(jsonStr.contains("\"version\":\"2.0\""))
        assertTrue(jsonStr.contains("\"POSITION\":0"))
        assertTrue(jsonStr.contains("\"COLOR_0\":2"))

        val binChunkLen = bb.int
        assertEquals(0x004E4942, bb.int) // "BIN\0"
        assertEquals(0, binChunkLen % 4)
        assertTrue(binChunkLen >= 4 * 12 * 3 + 12 * 4)
    }

    @Test
    fun exportsValidObjPlyAndBinaryStl() {
        val mesh = sampleTetrahedron()

        val obj = MeshExporters.toObj(mesh)
        assertTrue(obj.contains("o kalip3d_scan"))
        assertTrue(obj.contains("v 0.00000 0.10000 0.00000"))
        assertTrue(obj.contains("f 1//1 2//2 3//3"))

        val ply = MeshExporters.toPly(mesh)
        assertTrue(ply.startsWith("ply\nformat ascii 1.0"))
        assertTrue(ply.contains("element vertex 4"))
        assertTrue(ply.contains("element face 4"))

        val stl = MeshExporters.toBinaryStl(mesh)
        assertEquals(84 + 4 * 50, stl.size)
        val triCount = ByteBuffer.wrap(stl, 80, 4).order(ByteOrder.LITTLE_ENDIAN).int
        assertEquals(4, triCount)
    }
}
