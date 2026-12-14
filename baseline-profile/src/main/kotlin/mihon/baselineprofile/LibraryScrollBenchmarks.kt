package mihon.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.internal.runner.junit4.AndroidJUnit4ClassRunner
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Physical-device Macrobenchmark for Library Home / grid fling frame timing.
 * Run on Razr Fold (compact + expanded) and 6 GB TCL tablet via:
 * ./gradlew :baseline-profile:connectedBenchmarkReleaseAndroidTest
 */
@RunWith(AndroidJUnit4ClassRunner::class)
class LibraryScrollBenchmarks {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun scrollCompilationNone() = scroll(CompilationMode.None())

    @Test
    fun scrollCompilationBaselineProfiles() =
        scroll(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun scroll(compilationMode: CompilationMode) {
        rule.measureRepeated(
            packageName = TARGET_PACKAGE_NAME,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = compilationMode,
            startupMode = StartupMode.WARM,
            iterations = 5,
            setupBlock = {
                pressHome()
                startActivityAndWait()
                device.waitForIdle()
            },
            measureBlock = {
                val scrollable = device.wait(Until.findObject(By.scrollable(true)), 5_000) ?: return@measureRepeated
                repeat(3) {
                    scrollable.fling(Direction.DOWN)
                    device.waitForIdle()
                }
                repeat(3) {
                    scrollable.fling(Direction.UP)
                    device.waitForIdle()
                }
            },
        )
    }
}
