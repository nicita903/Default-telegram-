package com.vector.messenger.feature.media

internal enum class DocumentFormat(val label: String, val badge: String) {
    Pdf("PDF", "PDF"), Apk("Android package", "APK"), Archive("Archive", "ZIP"),
    Word("Word document", "DOC"), Sheet("Spreadsheet", "XLS"), Slides("Presentation", "PPT"),
    Code("Source code", "</>"), Audio("Audio", "♪"), Other("Document", "FILE");

    companion object {
        fun of(name: String, mime: String): DocumentFormat {
            val ext = extension(name)
            return when {
                ext == "APK" || mime == "application/vnd.android.package-archive" -> Apk
                ext == "PDF" || mime == "application/pdf" -> Pdf
                ext in setOf("ZIP", "RAR", "7Z", "GZ", "TAR", "BZ2", "XZ") -> Archive
                ext in setOf("DOC", "DOCX", "ODT", "RTF") -> Word
                ext in setOf("XLS", "XLSX", "CSV", "ODS") -> Sheet
                ext in setOf("PPT", "PPTX", "ODP", "KEY") -> Slides
                ext in setOf("KT", "KTS", "JAVA", "JS", "TS", "PY", "RS", "GO", "C", "CPP", "H", "CS", "HTML", "CSS", "XML", "JSON", "SH", "PS1", "SQL", "SWIFT", "RB", "PHP", "YAML", "YML") -> Code
                mime.startsWith("audio/") || ext in setOf("MP3", "FLAC", "WAV", "AAC", "OGG", "M4A", "OPUS") -> Audio
                else -> Other
            }
        }

        fun extension(name: String) = name.substringAfterLast('.', "").uppercase(java.util.Locale.ROOT)
            .takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) }.orEmpty()
    }
}
