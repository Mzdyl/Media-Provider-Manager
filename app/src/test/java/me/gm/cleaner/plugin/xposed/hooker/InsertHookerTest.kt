package me.gm.cleaner.plugin.xposed.hooker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InsertHookerTest {
    @Test
    fun identifiesAndroidDataAndObbDirectoriesCaseInsensitively() {
        assertTrue(InsertHooker.isAndroidDataOperation("Android/data"))
        assertTrue(InsertHooker.isAndroidDataOperation("Android/data/"))
        assertTrue(InsertHooker.isAndroidDataOperation("Android/data/com.example/files/"))
        assertTrue(InsertHooker.isAndroidDataOperation("ANDROID/OBB/com.example/"))
        assertTrue(InsertHooker.isAndroidDataOperation("android/obb"))
    }

    @Test
    fun normalizesBackslashesAndDotSegments() {
        assertTrue(InsertHooker.isAndroidDataOperation("Android\\data\\com.example\\files"))
        assertTrue(InsertHooker.isAndroidDataOperation("Pictures/../Android/data/com.example/"))
        assertFalse(InsertHooker.isAndroidDataOperation("Android/data/../Pictures/"))
        assertFalse(InsertHooker.isAndroidDataOperation("Android/obb/../DCIM/Camera/"))
        assertFalse(InsertHooker.isAndroidDataOperation("Android\\data\\..\\Download"))
    }

    @Test
    fun rejectsUnrelatedAndEmptyPaths() {
        assertFalse(InsertHooker.isAndroidDataOperation(null))
        assertFalse(InsertHooker.isAndroidDataOperation(""))
        assertFalse(InsertHooker.isAndroidDataOperation("Android/data2/com.example/"))
        assertFalse(InsertHooker.isAndroidDataOperation("Android/obb2/"))
        assertFalse(InsertHooker.isAndroidDataOperation("Pictures/Android/data/"))
        assertFalse(InsertHooker.isAndroidDataOperation("DCIM/Camera/"))
    }
}
