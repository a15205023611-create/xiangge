package com.wequn.sender

import com.wequn.sender.data.model.AdTemplate
import com.wequn.sender.data.model.SendLogEntry
import com.wequn.sender.data.model.SendOrder
import com.wequn.sender.data.model.SendRecordStatus
import com.wequn.sender.data.repository.AppDataRepository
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
    fun template_tracksOrderedImagesAndContent() {
        val template = AdTemplate(
            name = "促销海报",
            text = "  全场限时特惠！  ",
            imagePath1 = "/tmp/img1.jpg",
            imagePath2 = "/tmp/img2.png"
        )

        assertEquals(listOf("/tmp/img1.jpg", "/tmp/img2.png"), template.imagePaths())
        assertTrue(template.hasAnyContent())
        assertEquals("全场限时特惠！", template.previewText())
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
    fun repository_persistsTemplatesChecklistConfigAndLogsAcrossRestarts() {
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
                sendOrder = SendOrder.TEXT_FIRST,
                autoStartFloatingBar = true
            )
        }
        repo1.appendLog(
            SendLogEntry(
                templateName = custom.name,
                groupName = "微信多选群聊",
                status = SendRecordStatus.SHARED_IMAGES,
                message = "已唤起微信转发 2 张图片"
            )
        )

        val repo2 = AppDataRepository(dir)
        val reloaded = repo2.state.value

        assertEquals(custom.id, reloaded.selectedTemplateId)
        assertTrue(reloaded.templates.any { it.name == "双十一活动" && it.imagePaths().size == 2 })
        assertEquals(listOf("群A", "群B"), reloaded.groups.map { it.name })
        assertEquals(SendOrder.TEXT_FIRST, reloaded.config.sendOrder)
        assertTrue(reloaded.config.autoStartFloatingBar)
        assertEquals(1, reloaded.logs.size)
        assertEquals(SendRecordStatus.SHARED_IMAGES, reloaded.logs.first().status)
    }

    @Test
    fun repository_loadsLegacyV1StateJsonGracefully() {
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
                "targetMode": "ALL_SAVED_GROUPS",
                "groupIntervalSeconds": 8,
                "dryRunPreview": true,
                "sendOrder": "TEXT_FIRST"
              },
              "logs": [
                {
                  "id": "log-1",
                  "timestamp": 1700000000000,
                  "templateName": "旧版保留模板",
                  "groupName": "旧群",
                  "status": "SUCCESS",
                  "message": "ok"
                }
              ]
            }
        """.trimIndent()
        File(dir, "wequn_state.json").writeText(legacyJson, Charsets.UTF_8)

        val repo = AppDataRepository(dir)
        val state = repo.state.value
        assertEquals(1, state.templates.size)
        assertEquals("旧版保留模板", state.templates.first().name)
        assertEquals(listOf("/old/1.jpg", "/old/2.jpg"), state.templates.first().imagePaths())
        assertEquals(1, state.logs.size)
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
}
