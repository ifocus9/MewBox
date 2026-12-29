package com.mewbox.tv.api.smb

import com.mewbox.tv.bean.SmbFileItem
import com.mewbox.tv.bean.SmbFileType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbModelsTest {

    @Test
    fun `SmbFileType classifies video audio image document and directory`() {
        assertEquals(SmbFileType.DIRECTORY, SmbFileType.fromName("movie.mp4", isDirectory = true))
        assertEquals(SmbFileType.VIDEO, SmbFileType.fromName("Avatar.2009.2160p.MKV", isDirectory = false))
        assertEquals(SmbFileType.VIDEO, SmbFileType.fromName("clip.m2ts", isDirectory = false))
        assertEquals(SmbFileType.AUDIO, SmbFileType.fromName("bgm.flac", isDirectory = false))
        assertEquals(SmbFileType.IMAGE, SmbFileType.fromName("poster.jpg", isDirectory = false))
        assertEquals(SmbFileType.DOCUMENT, SmbFileType.fromName("subtitle.ass", isDirectory = false))
        assertEquals(SmbFileType.OTHER, SmbFileType.fromName("archive.bin", isDirectory = false))
    }

    @Test
    fun `SmbClientManager path helpers normalize slashes cleanly`() {
        assertEquals("", SmbClientManager.normalizeSmbPath("/\\"))
        assertEquals("Movies\\4K\\test.mkv", SmbClientManager.normalizeSmbPath("/Movies/4K/test.mkv/"))
        assertEquals("Movies\\Action", SmbClientManager.joinSmbPath("Movies/", "\\Action"))
        assertEquals("Movies", SmbClientManager.parentSmbPath("Movies\\Action"))
        assertEquals("", SmbClientManager.parentSmbPath("Movies"))
    }

    @Test
    fun `SmbFileType isEditableText recognizes common text extensions only`() {
        assertTrue(SmbFileItem("readme.MD", "readme.MD", isDirectory = false, size = 10, lastModifiedMs = 0).isEditableText)
        assertTrue(SmbFileType.isEditableText("subtitle.srt", isDirectory = false))
        assertTrue(SmbFileType.isEditableText("config.json", isDirectory = false))
        assertTrue(SmbFileType.isEditableText("notes.txt", isDirectory = false))
        assertTrue(SmbFileType.isEditableText("docker-compose.yml", isDirectory = false))
        assertFalse(SmbFileType.isEditableText("notes.txt", isDirectory = true))
        assertFalse(SmbFileType.isEditableText("manual.pdf", isDirectory = false))
        assertFalse(SmbFileType.isEditableText("movie.mkv", isDirectory = false))
        assertFalse(SmbFileType.isEditableText("archive.bin", isDirectory = false))
    }
}
