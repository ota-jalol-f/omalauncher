package dev.omalauncher.desk.shell

object DeskProtocol {
    const val CREATE = 1
    const val SURFACE = 2
    const val RESIZE = 3
    const val RELEASE = 4
    const val LAUNCH = 5
    const val MOTION = 6
    const val KEY = 7
    const val PING = 8
    const val EXIT = 9
    const val AUDIO_SET = 10
    const val AUDIO_GET = 11
    const val TASKS = 13
    const val DISPLAY_SIZE = 14
    const val DISPLAY_DENSITY = 15
    const val SETTING_GET = 16
    const val SETTING_PUT = 17
    const val GRANT = 18
    const val LIST = 19
    const val FILE_OP = 20
    const val MEDIA_URI = 21
    const val POWER_KEY = 22
    const val SLEEP = 23
    const val FOCUS_DISPLAY = 24
    const val FOCUS_TASK = 25
    const val SCREENSHOT = 26
    const val KEYBOARDS = 27
    const val MICROPHONE = 28
    const val LANGUAGE = 29
    const val MIRROR = 30
    const val LAST = MIRROR

    const val EVENT_POWER_PRESSED = 1
    const val EVENT_HARDWARE_KEY = 2
    const val EVENT_MOUSE = 3
    const val POWER_SETTING = "power_button_short_press"

    const val KEYBOARD_NAME = "Omalauncher desk keyboard"
    const val BACK_MICROPHONE = "back"

    const val OP_DELETE = 1
    const val OP_RENAME = 2
    const val OP_MKDIR = 3

    const val SHELL_CLASS = "dev.omalauncher.desk.shell.DeskShell"
    const val METHOD_ATTACH = "desk-shell"
    const val EXTRA_SHELL = "shell"
    const val EXTRA_APP = "app"

    const val DISPLAY_FLAGS =
        (1 shl 0) or (1 shl 3) or (1 shl 6) or (1 shl 8) or (1 shl 10) or (1 shl 11) or (1 shl 12) or (1 shl 14)

    const val IME_POLICY_FALLBACK_DISPLAY = 1
}
