package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.io.File


class EquipmentTest {
    private val assets=File("src/main/assets")
    @Test fun everyOfflinePageContainsAJpeg(){
        for(book in 0..1)for(page in 1..(if(book==0)20 else 2)){
            val file=File(assets,manualFile(book,page))
            val bytes=file.readBytes()
            assertTrue(file.name,bytes.size>10000)
            assertEquals(0xff,bytes.first().toInt() and 255)
            assertEquals(0xd8,bytes[1].toInt() and 255)
            assertEquals(0xd9,bytes.last().toInt() and 255)
        }
    }
    @Test fun bundledCatalogDoesNotEmbedBookOrPhotoBlobs(){
        val html=File(assets,"gear/index.html").readText()
        assertTrue(html.length<600000)
        assertTrue(html.contains("/manual/"))
        assertTrue(html.contains("default-src 'none'"))
        assertFalse(html.contains("scene-giantxc2"))
        assertTrue(html.contains("scene-giantxc3.jpg"))
    }
}
