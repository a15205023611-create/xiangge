package com.wequn.sender

import com.wequn.sender.data.model.AdTemplate
import com.wequn.sender.data.model.SendEngineMode
import com.wequn.sender.data.model.SendLogEntry
import com.wequn.sender.data.model.SendOrder
import com.wequn.sender.data.model.SendRecordStatus
import com.wequn.sender.data.model.TargetSourceMode
import com.wequn.sender.data.repository.AppDataRepository
import com.wequn.sender.engine.WeChatNodeFinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppCoreLogicTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun template_rendersPlaceholderAndTracksImages() {
        val template = AdTemplate(
            name = "促销海报",
            text = "欢迎 {群名} 的朋友们！",
            imagePath1 = "/tmp/img1.jpg",
            imagePath2 = "/tmp/img2.png"
        )

        assertEquals(listOf("/tmp/img1.jpg", "/tmp/img2.png"), template.imagePaths())
        assertTrue(template.hasAnyContent())
        assertEquals("欢迎 VIP1群 的朋友们！", template.renderTextForGroup("VIP1群", true))
        assertEquals("欢迎 {群名} 的朋友们！", template.renderTextForGroup("VIP1群", false))
    }

    @Test
    fun emptyTemplate_reportsNoContent() {
        val template = AdTemplate(name = "空模板", text = "   ", imagePath1 = null, imagePath2 = "")
        assertFalse(template.hasAnyContent())
        assertTrue(template.imagePaths().isEmpty())
    }

    @Test
    fun parseGroupNames_supportsMultipleDelimitersAndDeduplicates() {
        val raw = """
            VIP客户1群
            VIP客户2群, 老客福利群，新品体验群; VIP客户1群；  
              测试群  
        """.trimIndent()

        val parsed = AppDataRepository.parseGroupNames(raw)
        assertEquals(
            listOf("VIP客户1群", "VIP客户2群", "老客福利群", "新品体验群", "测试群"),
            parsed
        )
    }

    @Test
    fun repository_persistsDualModeConfigTemplatesGroupsAndLogs() {
        val dir = tempFolder.newFolder("wequn_repo")
        val repo1 = AppDataRepository(dir)
        assertEquals(SendEngineMode.AUTO_ACCESSIBILITY, repo1.state.value.config.engineMode)
        assertEquals(TargetSourceMode.ALL_SAVED_GROUPS, repo1.state.value.config.targetMode)

        val custom = AdTemplate(
            name = "双十一活动",
            text = "全场满减！",
            imagePath1 = "/fake/a.jpg",
            imagePath2 = "/fake/b.jpg"
        )
        repo1.saveTemplate(custom)
        assertEquals(2, repo1.addGroupsFromText("群A\n群B\n群A"))
        assertEquals(1, repo1.addExcludedGroupsFromText("家人群"))

        repo1.updateConfig {
            copy(
                engineMode = SendEngineMode.NATIVE_SHARE,
                sendOrder = SendOrder.IMAGES_FIRST,
                groupIntervalSeconds = 12
            )
        }
        repo1.appendLog(
            SendLogEntry(
                templateName = custom.name,
                groupName = "群A",
                status = SendRecordStatus.SUCCESS,
                message = "已发送 文字+2张图片"
            )
        )

        val repo2 = AppDataRepository(dir)
        val reloaded = repo2.state.value

        assertEquals(custom.id, reloaded.selectedTemplateId)
        assertEquals(SendEngineMode.NATIVE_SHARE, reloaded.config.engineMode)
        assertEquals(SendOrder.IMAGES_FIRST, reloaded.config.sendOrder)
        assertEquals(listOf("家人群"), reloaded.config.excludedGroupNames)
        assertEquals(1, reloaded.logs.size)
    }

    @Test
    fun repository_loadsLegacyJsonGracefully() {
        val dir = tempFolder.newFolder("wequn_legacy")
        val legacyJson = """
            {
              "templates": [
                {
                  "id": "tpl-1",
                  "name": "旧版保留模板",
                  "text": "老版本文案",
                  "imagePath1": "/old/1.jpg",
                  "imagePath2": "/old/2.jpg",
                  "updatedAt": 1700000000000
                }
              ],
              "selectedTemplateId": "tpl-1",
              "groups": [],
              "config": {
                "sendOrder": "IMAGES_FIRST"
              },
              "logs": []
            }
        """.trimIndent()
        File(dir, "wequn_state.json").writeText(legacyJson, Charsets.UTF_8)

        val repo = AppDataRepository(dir)
        assertEquals("旧版保留模板", repo.state.value.templates.first().name)
        assertEquals(SendEngineMode.AUTO_ACCESSIBILITY, repo.state.value.config.engineMode)
    }

    @Test
    fun ignoredGroupListLabel_filtersOldAndNewWeChatSystemEntries() {
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel(""))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("群聊"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("群聊(18)"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("群聊（25）"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("18个群聊"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("新的朋友"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("仅聊天的朋友"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("A"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("(42)"))

        assertFalse(WeChatNodeFinder.isIgnoredGroupListLabel("VIP客户福利1群"))
        assertFalse(WeChatNodeFinder.isIgnoredGroupListLabel("2026新品团购群"))
    }

    @Test
    fun readingOrderComparator_sortsGalleryGridLeftToRightThenTopToBottom() {
        data class Box(val name: String, val top: Int, val left: Int)
        val unsorted = listOf(
            Box("row2_col1", top = 500, left = 20),
            Box("row1_col2", top = 215, left = 320),
            Box("row1_col1", top = 200, left = 20),
            Box("row1_col3", top = 205, left = 620)
        )
        val sorted = unsorted.sortedWith { a, b ->
            WeChatNodeFinder.compareReadingOrder(a.top, a.left, b.top, b.left)
        }
        assertEquals(
            listOf("row1_col1", "row1_col2", "row1_col3", "row2_col1"),
            sorted.map { it.name }
        )
    }

    @Test
    fun repository_deletingLastTemplateRecreatesDefault() {
        val dir = tempFolder.newFolder("wequn_delete")
        val repo = AppDataRepository(dir)
        val onlyId = repo.state.value.templates.first().id
        repo.deleteTemplate(onlyId)
        assertEquals(1, repo.state.value.templates.size)
        assertNotNull(repo.state.value.selectedTemplateId)
    }

    @Test
    fun repository_persistsAndClearsSendCheckpoint() {
        val dir = tempFolder.newFolder("wequn_checkpoint")
        val repo1 = AppDataRepository(dir)
        assertFalse(repo1.state.value.checkpoint.hasProgress())

        repo1.recordGroupInCheckpoint("tpl-1", "促销模板", TargetSourceMode.ALL_SAVED_GROUPS, "群1")
        repo1.recordGroupInCheckpoint("tpl-1", "促销模板", TargetSourceMode.ALL_SAVED_GROUPS, "群2")
        repo1.recordGroupInCheckpoint("tpl-1", "促销模板", TargetSourceMode.ALL_SAVED_GROUPS, "群1")

        // Reload from disk to simulate app/process restart after interruption
        val repo2 = AppDataRepository(dir)
        val cp = repo2.state.value.checkpoint
        assertTrue(cp.hasProgress())
        assertEquals(listOf("群1", "群2"), cp.sentGroupNames)
        assertEquals("群1", cp.lastGroupName)
        assertEquals("促销模板", cp.templateName)

        // Clearing checkpoint after completing a full cycle
        repo2.clearCheckpoint()
        val repo3 = AppDataRepository(dir)
        assertFalse(repo3.state.value.checkpoint.hasProgress())
        assertTrue(repo3.state.value.checkpoint.sentGroupNames.isEmpty())
    }
}
