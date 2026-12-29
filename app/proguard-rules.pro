# Dual-Mode Keyboard R8 / ProGuard rules
# AndroidX / AppCompat consumer rules and manifest components are kept automatically by AGP/AAPT2.

# Keep persisted enum names serialized via Enum.name in SharedPreferences
-keep enum com.bg5jum.dualkeyboard.transport.TransportMode { *; }
-keep enum com.bg5jum.dualkeyboard.settings.KeyboardLayoutMode { *; }
