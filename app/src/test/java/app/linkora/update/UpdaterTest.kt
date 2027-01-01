package app.linkora.update

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdaterTest {
    @Test
    fun selectsArm64ApkWhenDeviceSupports64Bit() {
        assertEquals(
            "app-release.apk",
            Updater.apkAssetNameForAbis(arrayOf("arm64-v8a", "armeabi-v7a", "armeabi")),
        )
    }

    @Test
    fun selectsArm32ApkOn32BitOnlyPhones() {
        assertEquals(
            "app-armeabi-v7a-release.apk",
            Updater.apkAssetNameForAbis(arrayOf("armeabi-v7a", "armeabi")),
        )
    }
}
