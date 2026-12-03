-keep class hev.htproxy.TProxyService { *; }

# Shrinking stays on (the APK stays small) but names are not scrambled, so a crash report in About reads as plain
# class and method names with line numbers. No mapping file has to be kept with each release.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
