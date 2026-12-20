package dev.omalauncher.linux

internal object NativeMesa {
    const val HOME = "/usr/local/omalauncher-gpu"
    const val LIBRARY = "$HOME/lib/dri/kgsl_dri.so"
    const val STAMP = "$HOME/archive.sha256"
    const val SHA256 = "30e9725fcb2ba353c359182716a8e0a3f468e0f99b099a74a09e4360f0bcd8d3"
    private const val URL =
        "https://github.com/lfdevs/mesa-for-android-container/releases/download/mesa-27.0.0-devel-20261129-r1/" +
            "mesa-for-android-container_27.0.0-devel-20261129-r1_archlinux_arm64.tar"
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
        val tmp = "/tmp/omalauncher-gpu-native"
        val icd = """{"file_format_version":"1.0.1","ICD":{"library_path":"$HOME/lib/libvulkan_freedreno.so","api_version":"1.4.368"}}"""
        val egl = """{"file_format_version":"1.0.0","ICD":{"library_path":"$HOME/lib/libEGL_mesa.so.0"}}"""
        return "{ trap 'rm -rf $tmp $HOME.new' EXIT; rm -rf $tmp $HOME.new && mkdir -p $tmp/out $HOME.new && cd $tmp && " +
            pacmanInstall(listOf("libdisplay-info")) + " && " +
            "curl -fL --retry 3 -o mesa.tar $URL && echo '$SHA256  mesa.tar' | sha256sum -c - && bsdtar -xf mesa.tar && " +
            "for p in mesa-1*.pkg.tar.xz vulkan-freedreno-1*.pkg.tar.xz; do bsdtar -xf \"\$p\" -C out usr/lib || exit 1; done && " +
            "cp -a out/usr/lib $HOME.new/lib && " +
            "printf '%s\\n' ${shellQuote(icd)} > $HOME.new/icd.json && printf '%s\\n' ${shellQuote(egl)} > $HOME.new/egl.json && " +
            "echo $SHA256 > $HOME.new/archive.sha256 && rm -rf $HOME && mv $HOME.new $HOME; }"
    }

    const val PROBE =
        "{ vk=\$(timeout 60 vulkaninfo --summary 2>/dev/null); echo \"\$vk\" | grep -E 'deviceName|driverID'; " +
            "echo \"\$vk\" | grep -q DRIVER_ID_MESA_TURNIP && " +
            "{ timeout 60 eglinfo -B -p wayland 2>/dev/null | grep 'renderer: zink' || { echo 'OpenGL: windows get no GPU'; false; }; }; }"
}
