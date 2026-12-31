/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui

import com.portalinstaller.data.transfer.TransferProgress
import com.portalinstaller.ui.controlcenter.CenterDetail
import com.portalinstaller.ui.controlcenter.CenterTab
import com.portalinstaller.ui.controlcenter.keepsScreenOn
import com.portalinstaller.viewmodel.BackupState
import com.portalinstaller.viewmodel.FileTransferState
import com.portalinstaller.viewmodel.InstallState
import com.portalinstaller.viewmodel.ProfileApplyState
import com.portalinstaller.viewmodel.UninstallState
import com.portalinstaller.viewmodel.UploadSummaryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which pages keep the phone's screen on. */
class ScreenOnPagesTest {
    @Test fun ofTheTabsOnlyTheRemoteKeepsTheScreenOn() {
        val awake = CenterTab.entries.filter { keepsScreenOn(it, CenterDetail.NONE, advancedTools = false, sending = false) }
        assertEquals(listOf(CenterTab.REMOTE), awake)
    }

    @Test fun theCallsPageKeepsItOnSoTheOpenPhoneCanBeRung() {
        CenterTab.entries.forEach { assertTrue(it.name, keepsScreenOn(it, CenterDetail.CALLS, advancedTools = false, sending = false)) }
        assertFalse(keepsScreenOn(CenterTab.HOME, CenterDetail.CALLS, advancedTools = true, sending = false))
    }

    @Test fun anyOtherPageOrTheDeviceToolsOverTheRemoteLetItSleep() {
        CenterDetail.entries.filter { it != CenterDetail.NONE && it != CenterDetail.CALLS }.forEach {
            assertFalse(it.name, keepsScreenOn(CenterTab.REMOTE, it, advancedTools = false, sending = false))
        }
        assertFalse(keepsScreenOn(CenterTab.REMOTE, CenterDetail.NONE, advancedTools = true, sending = false))
    }

    @Test fun sendingPhotosKeepsItOnEverywhere() {
        CenterTab.entries.forEach { assertTrue(it.name, keepsScreenOn(it, CenterDetail.NONE, advancedTools = false, sending = true)) }
        assertTrue(keepsScreenOn(CenterTab.HOME, CenterDetail.TIMERS, advancedTools = true, sending = true))
    }

    private fun tools(
        install: InstallState = InstallState.Idle,
        uninstall: UninstallState = UninstallState.Idle,
        profile: ProfileApplyState = ProfileApplyState.Idle,
        backup: BackupState = BackupState.Idle,
        upload: UploadSummaryState = UploadSummaryState.Idle,
        files: FileTransferState = FileTransferState.Idle,
    ) = toolsKeepScreenOn(install, uninstall, profile, backup, upload, files)

    @Test fun deviceToolsKeepItOnOnlyWhileTheyWork() {
        val progress = TransferProgress(1, 2)
        assertFalse(tools())
        assertTrue(tools(install = InstallState.Installing()))
        assertTrue(tools(uninstall = UninstallState.InProgress("com.example.app")))
        assertTrue(tools(profile = ProfileApplyState.Applying("Kids", 1, 2, "App")))
        assertTrue(tools(backup = BackupState.Creating(1, 2, "com.example.app")))
        assertTrue(tools(backup = BackupState.Restoring(1, 2, "com.example.app")))
        assertTrue(tools(upload = UploadSummaryState.Uploading(1, 2, progress)))
        assertTrue(tools(files = FileTransferState.Working(1, 2, progress)))
        assertFalse(tools(install = InstallState.Success, uninstall = UninstallState.Success, backup = BackupState.Success("ok"),
            upload = UploadSummaryState.Done(1, 0, 0), files = FileTransferState.Failed("no")))
    }
}
