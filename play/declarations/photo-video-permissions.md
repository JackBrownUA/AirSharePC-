# Photo and video permissions (READ_MEDIA_IMAGES, READ_MEDIA_VIDEO)
NOTE: First test whether the gallery works without these two permissions when "All files access" is granted on Android 13/14/16. If it does, remove both from AndroidManifest.xml and skip this declaration.
If kept: core functionality is a remote photo/video gallery browsed from a PC without touching the phone; Photo Picker cannot replace it. Data stays strictly on the local network.
