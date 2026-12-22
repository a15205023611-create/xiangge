package com.wequn.sender

import com.wequn.sender.data.model.AdTemplate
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
    fun repository_persistsTemplatesGroupsConfigAndLogsAcrossRestarts() {
        val dir = tempFolder.newFolder("wequn_repo")
        val repo1 = AppDataRepository(dir)

        val custom = AdTemplate(
            name = "双十一活动",
            text = "全场满减！",
            imagePath1 = "/fake/a.jpg",
            imagePath2 = "/fake/b.jpg"
        )
        repo1.saveTemplate(custom)
        val added = repo1.addGroupsFromText("群A\n群B\n群A")
        assertEquals(2, added)

        repo1.updateConfig {
            copy(
                sendOrder = SendOrder.IMAGES_FIRST,
                groupIntervalSeconds = 12,
                dryRunPreview = true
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

        // Reload from disk in a fresh repository instance
        val repo2 = AppDataRepository(dir)
        val reloaded = repo2.state.value

        assertEquals(custom.id, reloaded.selectedTemplateId)
        assertTrue(reloaded.templates.any { it.name == "双十一活动" && it.imagePaths().size == 2 })
        assertEquals(listOf("群A", "群B"), reloaded.groups.map { it.name })
        assertEquals(SendOrder.IMAGES_FIRST, reloaded.config.sendOrder)
        assertEquals(12, reloaded.config.groupIntervalSeconds)
        assertTrue(reloaded.config.dryRunPreview)
        assertEquals(1, reloaded.logs.size)
        assertEquals("群A", reloaded.logs.first().groupName)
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
    fun defaultTargetMode_isAllSavedGroups_andExcludedGroupsPersist() {
        val dir = tempFolder.newFolder("wequn_excluded")
        val repo1 = AppDataRepository(dir)
        assertEquals(TargetSourceMode.ALL_SAVED_GROUPS, repo1.state.value.config.targetMode)

        val added = repo1.addExcludedGroupsFromText("相亲相爱一家人\n公司工作群, 相亲相爱一家人")
        assertEquals(2, added)

        val repo2 = AppDataRepository(dir)
        assertEquals(listOf("相亲相爱一家人", "公司工作群"), repo2.state.value.config.excludedGroupNames)

        repo2.removeExcludedGroup("公司工作群")
        assertEquals(listOf("相亲相爱一家人"), repo2.state.value.config.excludedGroupNames)
    }

    @Test
    fun ignoredGroupListLabel_filtersSystemHeadersAndFootersOnly() {
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel(""))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("群聊"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("搜索"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("18个群聊"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("共 25 个群聊"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("A"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("(42)"))
        assertTrue(WeChatNodeFinder.isIgnoredGroupListLabel("保存到通讯录的群聊"))

        assertFalse(WeChatNodeFinder.isIgnoredGroupListLabel("VIP客户福利1群"))
        assertFalse(WeChatNodeFinder.isIgnoredGroupListLabel("2026新品团购群"))
        assertFalse(WeChatNodeFinder.isIgnoredGroupListLabel("测试群"))
    }
}
