package com.jitunicornfx.thurin

import com.github.ajalt.clikt.core.main
import com.jitunicornfx.thurin.cli.thurinCli

fun main(args: Array<String>) {
    thurinCli(ThurinContext.system()).main(args)
}
