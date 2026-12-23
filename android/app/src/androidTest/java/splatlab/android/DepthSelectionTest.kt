package splatlab.android

import org.junit.Assert.*
import org.junit.Test

class DepthSelectionTest {
    @Test fun sparseOrUnavailableDepthFallsBackWithoutInventingConfidence() {
        val raw = Raw(8,8,1,IntArray(64) { 800 },ByteArray(64) { -1 })
        val empty = raw.copy(quality=ByteArray(64))
        val full = raw.copy(automatic=true)
        assertSame(raw,selectDepth(raw) { error("Dense acquisition unnecessary") })
        assertSame(full,selectDepth(empty) { full })
        assertSame(full,selectDepth(null) { full })
        assertNull(selectDepth(empty) { null })
        assertNull(selectDepth(null) { null })
        val sparse = raw.copy(mm=IntArray(64) { if (it == 2) 800 else 0 })
        assertSame(sparse,selectDepth(sparse) { null })
        val patchy = Raw(16,16,2,IntArray(256) { if (it < 50) 500 else 0 },ByteArray(256) { -1 })
        assertSame(patchy,selectDepth(patchy) { error("Scene should use raw depth") })
        assertSame(full,selectDepth(patchy,true) { full })
    }
}
