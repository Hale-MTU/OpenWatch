package tech.mmarca.openwatch.devices.huawei

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Makes this band keep [faces] as a band does: its screen [width] by [height], the faces listed
 * with their titles, one made current or deleted, and a face sent over the file service added
 * and confirmed, made current.
 */
public fun FakeHuaweiBand.keepWatchFaces(faces: MutableList<HuaweiWatchFace>, width: Int = 194, height: Int = 368): FakeUploads {
    val done = huaweiTlv { int(0x7F, 100_000) }
    commands[0x27 to 0x01] = { huaweiTlv { string(0x01, "2.1"); short(0x02, width); short(0x03, height); byte(0x04, 1); byte(0x05, 1) } }
    commands[0x27 to 0x02] = {
        huaweiTlv {
            child(0x81) {
                for (face in faces) {
                    child(0x82) {
                        string(0x03, face.fileName)
                        string(0x04, face.version)
                        byte(0x05, (if (face.current) 1 else 0) or (if (face.factory) 2 else 0))
                    }
                }
            }
        }
    }
    commands[0x27 to 0x06] = { asked ->
        huaweiTlv {
            child(0x82) {
                for (name in asked.child(0x82)!!.children(0x83).mapNotNull { it.string(0x04) }) {
                    val title = faces.firstOrNull { it.fileName == name }?.title ?: continue
                    child(0x83) { string(0x04, name); string(0x05, title) }
                }
            }
        }
    }
    commands[0x27 to 0x03] = { operation ->
        val name = operation.string(0x01)
        when (operation.byte(0x03)) {
            1 -> faces.replaceAll { it.copy(current = it.fileName == name) }
            2 -> faces.removeAll { it.fileName == name }
        }
        done
    }
    commands[0x27 to 0x05] = { null }
    return takeFiles { fileName ->
        val (name, version) = fileName.split('_')
        faces += HuaweiWatchFace(name, version, current = false, factory = false, title = "Installed")
        push(0x27, 0x05, huaweiTlv { string(0x01, name); string(0x02, version); byte(0x03, 2) })
    }
}

/** A watch face file as a band's store sells them, made for [screen], with [face] packed inside. */
public fun watchFaceFile(screen: String, face: ByteArray, title: String = "Plain"): ByteArray {
    val inner = zip(mapOf("watchface.bin" to face))
    val description = "\uFEFF<?xml version=\"1.0\" encoding=\"UTF-8\"?><HwTheme><title>$title</title><screen>$screen</screen><version>1.2</version></HwTheme>"
    return zip(mapOf("description.xml" to description.toByteArray(), "com.huawei.watchface" to inner, "preview/cover.jpg" to ByteArray(4)))
}

private fun zip(entries: Map<String, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        for ((name, bytes) in entries) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}
