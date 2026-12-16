# LiveTVNow release rules (R8: removes unused code and scrambles names).
# Libraries used (Media3/ExoPlayer, OkHttp, AndroidX, Kotlin coroutines) ship their own rules.
# The app finds none of its own code by name at runtime, so nothing else needs keeping.

# Keep file and line numbers in crash reports (names stay scrambled; mapping.txt from the build decodes them).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# OkHttp's optional security providers that aren't in the app (silences warnings, doesn't change anything).
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# Harder to read: all remaining classes go into one package with short names, and members may be made more open.
# (Classes named in the manifest keep their names automatically.)
-repackageclasses ''
-allowaccessmodification
