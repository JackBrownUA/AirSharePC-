# Permissions Declaration Form: All files access (MANAGE_EXTERNAL_STORAGE)
Use case: **File management**
Core functionality: AirShare PC is a remote file manager for the phone's shared storage over local Wi-Fi (browse, stream/download with Range, upload with SHA-256, rename, move, copy, delete to recoverable trash, search, ZIP archives). The user chooses the shared folder (Downloads, Documents, Camera, or All Storage).
Why SAF/MediaStore are insufficient: Android 11+ blocks root storage and Download via ACTION_OPEN_DOCUMENT_TREE; arbitrary remote file-manager operations run from a browser while the phone runs as a foreground service; MediaStore only covers media.
Demo video: see demo-video-url.txt.
