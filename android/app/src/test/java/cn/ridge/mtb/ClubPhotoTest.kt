package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class ClubPhotoTest {
    @Test fun limitsLongestEdgeWithoutUpscaling(){
        assertEquals(1440 to 960,clubPhotoSize(6000,4000))
        assertEquals(960 to 1440,clubPhotoSize(4000,6000))
        assertEquals(320 to 180,clubPhotoSize(320,180))
        assertEquals(1 to 1440,clubPhotoSize(1,3000))
        assertThrows(IllegalArgumentException::class.java){clubPhotoSize(1,0)}
        assertThrows(IllegalArgumentException::class.java){clubPhotoSize(50000,50000)}
    }
    @Test fun responseMustFitBoundAndHaveJpegMarkers(){
        val frame=byteArrayOf(-1,-40,1,2,-1,-39)
        assertArrayEquals(frame,readClubJpeg(frame.inputStream(),6))
        assertThrows(IllegalArgumentException::class.java){readClubJpeg(frame.inputStream(),5)}
        assertThrows(IllegalArgumentException::class.java){readClubJpeg(frame.copyOf(5).inputStream(),6)}
        assertThrows(IllegalArgumentException::class.java){readClubJpeg("html".byteInputStream(),6)}
    }
}
