package app.linkora.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun detectsEmulatorFingerprints() {
        // AVD / android-emulator images
        assertTrue(
            Updater.isEmulatorFingerprint(
                "google/sdk_gphone64_x86_64/emu64xa:14/UE1A.230829.036/1234567:userdebug/dev-keys",
                "sdk_gphone64_x86_64", "sdk_gphone64_x86_64", "ranchu",
            ),
        )
        assertTrue(
            Updater.isEmulatorFingerprint(
                "generic/sdk/generic:7.0/NRD90M/123:eng/test-keys",
                "Android SDK built for x86", "sdk", "goldfish",
            ),
        )
        assertTrue(
            Updater.isEmulatorFingerprint(
                "Android/sdk_phone64_arm64/emu64a:14/UE1A/123:userdebug/dev-keys",
                "sdk_phone64_arm64", "sdk_phone64_arm64", "ranchu",
            ),
        )
        // Real phones must keep in-app updates enabled.
        assertFalse(
            Updater.isEmulatorFingerprint(
                "samsung/beyond1ltexx/beyond1lte:12/SP1A.210812.016/G973FXXSGHWA3:user/release-keys",
                "SM-G973F", "beyond1ltexx", "qcom",
            ),
        )
        assertFalse(
            Updater.isEmulatorFingerprint(
                "google/husky/husky:14/AP2A.240805.005/12025142:user/release-keys",
                "Pixel 8 Pro", "husky", "zuma",
            ),
        )
        assertFalse(Updater.isEmulatorFingerprint(null, null, null, null))
    }

    @Test
    fun parsesAssetTotalSizeFromRangeAndLength() {
        assertEquals(
            58_520_580L,
            Updater.parseAssetTotalSize("bytes 0-0/58520580", "1"),
        )
        assertEquals(
            51_867_446L,
            Updater.parseAssetTotalSize(null, "51867446"),
        )
        // Unknown total on the range line falls back to Content-Length.
        assertEquals(123L, Updater.parseAssetTotalSize("bytes 0-0/*", "123"))
        assertNull(Updater.parseAssetTotalSize("bytes 0-0/*", null))
        assertNull(Updater.parseAssetTotalSize(null, null))
        assertNull(Updater.parseAssetTotalSize("bytes 0-0/0", "0"))
    }
}
