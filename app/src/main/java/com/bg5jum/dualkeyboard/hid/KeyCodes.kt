package com.bg5jum.dualkeyboard.hid

/** HID 键盘 usage（USB HID Usage Tables，Keyboard/Keypad Page 0x07）。 */
object KeyCodes {
    fun letter(c: Char): Int = 0x04 + (c.lowercaseChar() - 'a')
    /** '1'..'9' -> 0x1E..0x26，'0' -> 0x27 */
    fun digit(c: Char): Int = if (c == '0') 0x27 else 0x1E + (c - '1')
    fun f(n: Int): Int = 0x3A + (n - 1) // F1..F12

    const val ENTER = 0x28
    const val ESC = 0x29
    const val BACKSPACE = 0x2A
    const val TAB = 0x2B
    const val SPACE = 0x2C
    const val MINUS = 0x2D
    const val EQUAL = 0x2E
    const val LEFT_BRACKET = 0x2F
    const val RIGHT_BRACKET = 0x30
    const val BACKSLASH = 0x31
    const val SEMICOLON = 0x33
    const val QUOTE = 0x34
    const val GRAVE = 0x35
    const val COMMA = 0x36
    const val PERIOD = 0x37
    const val SLASH = 0x38
    const val CAPS_LOCK = 0x39
    const val PRINT_SCREEN = 0x46
    const val SCROLL_LOCK = 0x47
    const val PAUSE = 0x48
    const val INSERT = 0x49
    const val HOME = 0x4A
    const val PAGE_UP = 0x4B
    const val DELETE = 0x4C
    const val END = 0x4D
    const val PAGE_DOWN = 0x4E
    const val RIGHT = 0x4F
    const val LEFT = 0x50
    const val DOWN = 0x51
    const val UP = 0x52

    /**
     * 将标准 US 布局可见 ASCII 字符、空格、换行与制表符映射为 (modifiers, usage)。
     * 不支持的字符（如中文）返回 null。
     */
    fun fromAscii(c: Char): Pair<Int, Int>? = when (c) {
        in 'a'..'z' -> 0 to letter(c)
        in 'A'..'Z' -> Modifier.LEFT_SHIFT to letter(c)
        in '0'..'9' -> 0 to digit(c)
        ' ' -> 0 to SPACE
        '\n' -> 0 to ENTER
        '\t' -> 0 to TAB
        '-' -> 0 to MINUS
        '=' -> 0 to EQUAL
        '[' -> 0 to LEFT_BRACKET
        ']' -> 0 to RIGHT_BRACKET
        '\\' -> 0 to BACKSLASH
        ';' -> 0 to SEMICOLON
        '\'' -> 0 to QUOTE
        '`' -> 0 to GRAVE
        ',' -> 0 to COMMA
        '.' -> 0 to PERIOD
        '/' -> 0 to SLASH
        '!' -> Modifier.LEFT_SHIFT to digit('1')
        '@' -> Modifier.LEFT_SHIFT to digit('2')
        '#' -> Modifier.LEFT_SHIFT to digit('3')
        '$' -> Modifier.LEFT_SHIFT to digit('4')
        '%' -> Modifier.LEFT_SHIFT to digit('5')
        '^' -> Modifier.LEFT_SHIFT to digit('6')
        '&' -> Modifier.LEFT_SHIFT to digit('7')
        '*' -> Modifier.LEFT_SHIFT to digit('8')
        '(' -> Modifier.LEFT_SHIFT to digit('9')
        ')' -> Modifier.LEFT_SHIFT to digit('0')
        '_' -> Modifier.LEFT_SHIFT to MINUS
        '+' -> Modifier.LEFT_SHIFT to EQUAL
        '{' -> Modifier.LEFT_SHIFT to LEFT_BRACKET
        '}' -> Modifier.LEFT_SHIFT to RIGHT_BRACKET
        '|' -> Modifier.LEFT_SHIFT to BACKSLASH
        ':' -> Modifier.LEFT_SHIFT to SEMICOLON
        '"' -> Modifier.LEFT_SHIFT to QUOTE
        '~' -> Modifier.LEFT_SHIFT to GRAVE
        '<' -> Modifier.LEFT_SHIFT to COMMA
        '>' -> Modifier.LEFT_SHIFT to PERIOD
        '?' -> Modifier.LEFT_SHIFT to SLASH
        else -> null
    }
}
