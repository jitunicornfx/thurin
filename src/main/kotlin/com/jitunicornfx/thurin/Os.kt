package com.jitunicornfx.thurin

enum class Os {
    WINDOWS, MAC, LINUX, OTHER;

    companion object {
        fun current(): Os {
            val name = System.getProperty("os.name").orEmpty().lowercase()
            return when {
                name.startsWith("windows") -> WINDOWS
                name.startsWith("mac") || name.contains("darwin") -> MAC
                name.contains("linux") -> LINUX
                else -> OTHER
            }
        }
    }
}
