package com.example.motionphoto

import java.io.File
import java.io.OutputStream

/** JPEG + XMP + MP4 -> tek dosya (Google Motion Photo formatı). Ayrı XML dosyası yok. */
object MotionPhotoWriter {

    private fun buildXmp(videoLength: Long, presentationUs: Long): ByteArray {
        val head = "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n"
        val body = """<x:xmpmeta xmlns:x="adobe:ns:meta/">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
    xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
    xmlns:Container="http://ns.google.com/photos/1.0/container/"
    xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
    GCamera:MotionPhoto="1"
    GCamera:MotionPhotoVersion="1"
    GCamera:MotionPhotoPresentationTimestampUs="$presentationUs">
   <Container:Directory>
    <rdf:Seq>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
     </rdf:li>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$videoLength" Item:Padding="0"/>
     </rdf:li>
    </rdf:Seq>
   </Container:Directory>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""
        return (head + body).toByteArray(Charsets.UTF_8)
    }

    fun write(jpeg: File, mp4: File, presentationUs: Long, out: OutputStream) {
        val jpg = jpeg.readBytes()
        val xmp = buildXmp(mp4.length(), presentationUs)
        val ns = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.US_ASCII)
        val segLen = 2 + ns.size + xmp.size
        require(segLen <= 0xFFFF) { "XMP çok büyük" }

        // XMP'yi baştaki APP0/APP1(Exif) segmentlerinden sonra ekle
        var pos = 2
        while (pos + 4 <= jpg.size && (jpg[pos].toInt() and 0xFF) == 0xFF) {
            val marker = jpg[pos + 1].toInt() and 0xFF
            if (marker != 0xE0 && marker != 0xE1) break
            val len = ((jpg[pos + 2].toInt() and 0xFF) shl 8) or (jpg[pos + 3].toInt() and 0xFF)
            pos += 2 + len
        }

        out.write(jpg, 0, pos)
        out.write(0xFF); out.write(0xE1)
        out.write(segLen shr 8); out.write(segLen and 0xFF)
        out.write(ns)
        out.write(xmp)
        out.write(jpg, pos, jpg.size - pos)
        mp4.inputStream().use { it.copyTo(out) }   // video dosyanın sonuna eklenir
    }
}
