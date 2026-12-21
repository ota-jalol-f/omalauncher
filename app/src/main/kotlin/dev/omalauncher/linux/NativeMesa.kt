package dev.omalauncher.linux

internal object NativeMesa {
    const val HOME = "/usr/local/omalauncher-gpu"
    const val LIBRARY = "$HOME/lib/dri/zink_dri.so"
    const val STAMP = "$HOME/archive.sha256"
    const val ASSET = "mesa-native/mesa.tar.xz"
    const val BUNDLE = "/usr/local/share/omalauncher/mesa-native.tar.xz"
    const val SHA256 = "e07ac895b4dcce4f11523819cb226621ebb595247c5cfe334bb56e0f4b6d79f8"
    private const val ICD = "$HOME/icd.json"
    private const val EGL = "$HOME/egl.json"

    val env =
        listOf(
            "LD_LIBRARY_PATH=$HOME/lib",
            "LIBGL_DRIVERS_PATH=$HOME/lib/dri",
            "GBM_BACKENDS_PATH=$HOME/lib/gbm",
            "VK_ICD_FILENAMES=$ICD",
            "VK_DRIVER_FILES=$ICD",
            "__EGL_VENDOR_LIBRARY_FILENAMES=$EGL",
            "MESA_LOADER_DRIVER_OVERRIDE=zink",
        )

    fun installScript(): String {
        val icd = """{"file_format_version":"1.0.1","ICD":{"library_path":"$HOME/lib/libvulkan_freedreno.so","api_version":"1.4.350"}}"""
        val egl = """{"file_format_version":"1.0.0","ICD":{"library_path":"$HOME/lib/libEGL_mesa.so.0"}}"""
        return "{ trap 'rm -rf $HOME.new $BUNDLE' EXIT; rm -rf $HOME.new && mkdir -p $HOME.new && " +
            "echo '$SHA256  $BUNDLE' | sha256sum -c - && tar -xJf $BUNDLE -C $HOME.new && " +
            "printf '%s\\n' ${shellQuote(icd)} > $HOME.new/icd.json && printf '%s\\n' ${shellQuote(egl)} > $HOME.new/egl.json && " +
            "echo $SHA256 > $HOME.new/archive.sha256 && rm -rf $HOME && mv $HOME.new $HOME; }"
    }

    const val PROBE =
        "{ vk=\$(env -u DISPLAY -u WAYLAND_DISPLAY timeout 60 vulkaninfo --summary 2>&1); echo \"\$vk\" | grep -E 'deviceName|driverID'; " +
            "echo \"\$vk\" | grep -q DRIVER_ID_MESA_TURNIP || { echo \"\$vk\" | tail -4; false; }; } && { " +
            "{ timeout 60 eglinfo -B -p wayland 2>/dev/null | grep 'renderer: zink' || { echo 'OpenGL: windows get no GPU'; false; }; }; }"
}
