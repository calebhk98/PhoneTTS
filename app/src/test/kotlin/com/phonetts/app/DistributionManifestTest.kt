package com.phonetts.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DistributionManifestTest {
    @Test
    fun apkInstallerAndBroadStorageAreExclusiveToGithub() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.packageManager
        val permissions =
            manager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions.orEmpty().toSet()

        assertEquals(BuildConfig.GITHUB_DISTRIBUTION, Manifest.permission.REQUEST_INSTALL_PACKAGES in permissions)
        assertEquals(BuildConfig.GITHUB_DISTRIBUTION, Manifest.permission.MANAGE_EXTERNAL_STORAGE in permissions)
        assertEquals(
            BuildConfig.GITHUB_DISTRIBUTION,
            manager.resolveContentProvider("${context.packageName}.fileprovider", 0) != null,
        )
        assertEquals(36, context.applicationInfo.targetSdkVersion)
    }
}
