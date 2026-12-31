package xin.origo.money

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class GuideProgressTest {
    private fun progress(access: Boolean = false, supported: Boolean = true, island: Boolean = false, alive: Boolean = false, previewed: Boolean = false) =
        GuideProgress(access, supported, island, alive, previewed)

    @Test fun 按顺序指向第一个没完成的步骤() {
        assertEquals(GuideStep.Access, progress().current)
        assertEquals(GuideStep.Island, progress(access = true, alive = true).current)
        assertEquals(2, progress(access = true, alive = true).finished)
        assertNull(progress(true, true, true, true, true).current)
    }

    @Test fun 不支持流体云的手机不出现这一步() {
        val p = progress(access = true, supported = false, alive = true, previewed = true)
        assertFalse(GuideStep.Island in p.steps)
        assertEquals(3, p.finished)
        assertNull(p.current)
    }

    @Test fun 无障碍被系统关掉后重新提示第一步() {
        assertEquals(GuideStep.Access, progress(access = false, island = true, alive = true, previewed = true).current)
    }
}
