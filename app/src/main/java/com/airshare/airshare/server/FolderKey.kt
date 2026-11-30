package com.airshare.airshare.server

enum class FolderKey(val id: String) {
    DOWNLOADS("downloads"),
    CAMERA("camera"),
    DOCUMENTS("documents"),
    ALL("all");

    companion object {
        fun fromAny(raw: String?): FolderKey? {
            val clean = raw?.trim() ?: return null
            if (clean.isEmpty()) return null
            return when (clean.lowercase()) {
                "downloads", "download" -> DOWNLOADS
                "camera", "camera roll", "dcim" -> CAMERA
                "documents" -> DOCUMENTS
                "all", "all storage" -> ALL
                else -> null
            }
        }
    }
}
