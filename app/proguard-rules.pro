-keep class hev.htproxy.TProxyService { *; }

# Shrinking stays on (the APK stays small) but names are not scrambled, so a crash report in About reads as plain
# class and method names. Line numbers may still shift where R8 inlines code; check a real report on the rc build.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
