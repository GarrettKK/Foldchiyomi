package mihon.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@LargeTest
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() {
        rule.collect(TARGET_PACKAGE_NAME) {
            pressHome()
            startActivityAndWait()
            device.waitForIdle()

            // Exercise Library Home scrolling (grid / shelf / rail)
            device.findObject(By.scrollable(true))?.let { scrollable ->
                scrollable.fling(Direction.DOWN)
                device.waitForIdle()
                scrollable.fling(Direction.UP)
                device.waitForIdle()
            }

            device.clickIfPresent(By.text("Updates"))
            device.clickIfPresent(By.text("History"))
            device.clickIfPresent(By.text("New Stories"), By.text("Browse"))
            device.clickIfPresent(By.text("Extensions"))
            device.clickIfPresent(By.text("More"))
        }
    }
}

private fun UiDevice.clickIfPresent(vararg selectors: BySelector) {
    for (selector in selectors) {
        val found = wait(Until.findObject(selector), 3_000)
        if (found != null) {
            found.click()
            waitForIdle()
            return
        }
    }
}
