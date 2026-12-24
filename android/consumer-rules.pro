# Ktor uses these only in its optional JVM debugger check, which catches Throwable.
# Android has neither management class. Keep all other missing-class warnings enabled.
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
