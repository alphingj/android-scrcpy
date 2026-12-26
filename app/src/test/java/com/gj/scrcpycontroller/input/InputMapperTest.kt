package com.gj.scrcpycontroller.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class InputMapperTest {
    @Test
    fun portraitVideoLetterboxedHorizontallyInSquareView() {
        // 1080x1920 view, 1080x2400 video: scale 0.8, content 864x1920 at x=108.
        val rect = InputMapper.contentRect(1080, 1920, 1080, 2400)!!
        assertEquals(108f, rect.left, 0.001f)
        assertEquals(0f, rect.top, 0.001f)
        assertEquals(864f, rect.width, 0.001f)
        assertEquals(1920f, rect.height, 0.001f)

        assertNull(InputMapper.map(50f, 500f, 1080, 1920, 1080, 2400))
        val center = InputMapper.map(108f + 432f, 960f, 1080, 1920, 1080, 2400)!!
        assertEquals(InputMapper.Point(540, 1200), center)
        val bottomRight = InputMapper.map(971f, 1919f, 1080, 1920, 1080, 2400)!!
        assertEquals(1078, bottomRight.x)
        assertEquals(2398, bottomRight.y)
    }

    @Test
    fun rotatedVideoPillarboxedVertically() {
        // 1080x1920 view, 2400x1080 video: scale 0.45, content 1080x486 at y=717.
        val rect = InputMapper.contentRect(1080, 1920, 2400, 1080)!!
        assertEquals(0f, rect.left, 0.001f)
        assertEquals(717f, rect.top, 0.001f)
        assertEquals(1080f, rect.width, 0.001f)
        assertEquals(486f, rect.height, 0.001f)

        assertNull(InputMapper.map(500f, 200f, 1080, 1920, 2400, 1080))
        assertNull(InputMapper.map(500f, 1500f, 1080, 1920, 2400, 1080))
        val center = InputMapper.map(540f, 960f, 1080, 1920, 2400, 1080)!!
        assertEquals(1200, center.x)
        assertEquals(540, center.y)
    }

    @Test
    fun clampedMappingKeepsActiveDragsInsideVideo() {
        val top = InputMapper.mapClamped(500f, 100f, 1080, 1920, 2400, 1080)
        assertNotNull(top)
        assertEquals(1111, top!!.x)
        assertEquals(0, top.y)

        val left = InputMapper.mapClamped(-20f, 400f, 1080, 1920, 1080, 2400)
        assertEquals(0, left!!.x)
        assertEquals(500, left.y)
    }

    @Test
    fun invalidDimensionsReturnNull() {
        assertNull(InputMapper.contentRect(0, 100, 100, 100))
        assertNull(InputMapper.contentRect(100, 100, 0, 100))
        assertNull(InputMapper.map(1f, 1f, 100, 100, 0, 100))
    }
}
